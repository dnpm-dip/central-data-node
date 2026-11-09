package de.dnpm.ccdn.connector

import de.dnpm.ccdn.connector.BfarmConnectorImpl.Token
import de.dnpm.ccdn.core.bfarm
import de.dnpm.ccdn.core.bfarm.CDN
import de.dnpm.dip.model.{HealthInsurance, Id, Site}
import de.dnpm.dip.service.mvh.TransferTAN
import de.dnpm.bfarm.model.base.LibraryType
import de.dnpm.dip.service.mvh.Submission.Type
import org.scalamock.scalatest.AsyncMockFactory
import org.scalatest.BeforeAndAfter
import org.scalatest.flatspec.AsyncFlatSpec
import play.api.libs.json.{JsValue, Json, Writes}
import play.api.libs.ws._

import java.time.LocalDate
import java.util.UUID.randomUUID
import java.util.concurrent.{Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.{Future, Promise}

class BfarmConnectorImplTests extends AsyncFlatSpec
  with AsyncMockFactory
  with BeforeAndAfter
{
  behavior of "BfarmConnectorProviderImpl"


  private def makeFakeReport: bfarm.SubmissionReport = {
    import bfarm.SubmissionReport.DiseaseType.Oncological
    bfarm.SubmissionReport(
      LocalDate.now,
      Type.Initial,
      Id[TransferTAN](randomUUID.toString),
      Id[Site]("260832299"),
      Id[CDN]("KDKTUE005"),
      Oncological,
      LibraryType.WGSLr,
      HealthInsurance.Type.UNK
    )
  }

  //how many documents are uploaded
  val nUploads = 10
  val LongTokenLifetime = 133742 //random amount of seconds long enough to run the test
  val ZeroTokenLifetime = 5 //BfarmConnectorImpl clears the token 5 seconds before formal expiration
  val apiUrlAddress ="somewhere" //just random values
  val authUrlAddress ="someplaceelse"
  //increments every time a token is fetched, should increase once
  val bfarmConnectorConfig = BfarmConnectorImpl.Config(
    apiUrlAddress, authUrlAddress, "clientValue", "geh heim", Some(1)
  )

  trait CustomRequest extends StandaloneWSRequest with DefaultBodyWritables {
    type Self = CustomRequest
    type Response = CustomResponse
  }
  trait CustomResponse extends StandaloneWSResponse { }

  class CustomTestException extends Exception("arsrtfhg")


  private def makeToken(tokenExpiration:Int):Token =
    Token(
      "access_tokenVALUE",
      tokenExpiration.toLong,
      tokenExpiration,
      "scopeVALUE",
      "token_typeVALUE")

  private val waitScheduler = Executors.newSingleThreadScheduledExecutor()
  /**
   * Used to wait in a for comprehension. This resolves race conditions
   * when trying to simulate an (immediately) expiring token
   */
  private def waitForTokenClear():Future[Unit] ={
    val p=Promise[Unit]()
    waitScheduler.schedule(() => p.success(()), 150,TimeUnit.MILLISECONDS)
    p.future
  }

  implicit val format: Writes[Token] = Json.writes[Token]

  private class TestFixture(tokenExpiration:Int,tokenFetchSucceeds:Boolean, uploadSucceeds:Boolean = true,
                            uploadFailure:Option[Throwable] = None) {
    val tokenFetchCounter = new AtomicInteger(0)
    val mockHttpClient:StandaloneWSClient = stub[StandaloneWSClient]

    //Auth mocks
    val pseudoToken:Token = makeToken(tokenExpiration)
    val mockAuthRequest:CustomRequest = stub[CustomRequest]
    val mockAuthResponse:mockAuthRequest.Response = stub[mockAuthRequest.Response]

    (mockHttpClient.url _).when(authUrlAddress).returns(mockAuthRequest)
    (mockAuthRequest.withRequestTimeout _).when(*).returns(mockAuthRequest)
    (mockAuthRequest.post(_:Map[String,Seq[String]])(_:BodyWritable[Map[String,Seq[String]]]))
      .when(*,*)
      .onCall(_ => {
        tokenFetchCounter.incrementAndGet()
        if(tokenFetchSucceeds)
          Future.successful(mockAuthResponse)
        else
          Future.failed(new CustomTestException())
      })
    (() => mockAuthResponse.status).when().returns(200)
    //point of this test: token should only be requested once

    (mockAuthResponse.body[JsValue](_:BodyReadable[JsValue]))
      .when(*).returns(Json.toJson(pseudoToken))

    //Upload mocks
    private val mockUploadRequest = stub[CustomRequest]
    private val mockUploadResponse = stub[mockUploadRequest.Response]
    (mockHttpClient.url _).when(apiUrlAddress).returns(mockUploadRequest)
    (mockUploadRequest.withHttpHeaders _).when(*).returns(mockUploadRequest)
    (mockUploadRequest.withRequestTimeout _).when(*).returns(mockUploadRequest)
    (mockUploadRequest.post(_:Map[String,Seq[String]])(_:BodyWritable[Map[String,Seq[String]]]))
      .when(*,*).returns(uploadFailure.map(Future.failed).getOrElse(Future.successful(mockUploadResponse)))
    (() => mockUploadResponse.status).when().returns(
      if (uploadSucceeds) 200 else 420) //420 as failure response code for testing purposes

    implicit val errorWriter:Writes[BfarmConnectorImpl.Error] = Json.writes[BfarmConnectorImpl.Error]
    (mockUploadResponse.body[JsValue](_:BodyReadable[JsValue])).when(*).returns(
      //this mock only returns failures, you have to expand the mock if you plan to read JSON responses of successful uploads
      //some randomly picked values that will end up in the error message of the uploadtest
      Json.toJson(BfarmConnectorImpl.Error(420,"errorVal","420","msgVal")))

    val toTest = new BfarmConnectorImpl(
      bfarmConnectorConfig,
      mockHttpClient)
  }

  ////////////////////////////////////////////////// Testcases

  it must "only fetch one token to make multiple uploads in short time" in {
    val fixture = new TestFixture(LongTokenLifetime,true)

    assertResult(0)(fixture.tokenFetchCounter.get())
    val submissionReports = List.fill(nUploads)(makeFakeReport)

    for {
      _ <- Future.traverse(submissionReports)(fixture.toTest.upload)
    } yield assertResult(1)(fixture.tokenFetchCounter.get())
  }

  it must "fetch a new token for subsequent uploads if it expires during a series of uploads" in {
    val fixture = new TestFixture(ZeroTokenLifetime,true)

    //SchedulerService does NOT guarantee blocking immediate call, even if the delay is
    // zero or less, so this test has a runcondition. Therefore strictly speaking this
    // test has a race condition, but the waits should usually resolve it
    for {
      _ <- (assertResult(0, "Tokenfetchcounter should be initialized to zero before test")
              (fixture.tokenFetchCounter.get()))
      _ <- fixture.toTest.upload(makeFakeReport)
      _ <- waitForTokenClear()
      _ <- assertResult(1, "Tokenfetch appearantly did not tirgger")(fixture.tokenFetchCounter.get())
      _ <- fixture.toTest.upload(makeFakeReport)
      _ <- waitForTokenClear()
      _ <- assertResult(2)(fixture.tokenFetchCounter.get())//last time this failed, there was a mismatch of exceptions, but could be anything
      _ <- fixture.toTest.upload(makeFakeReport)
      _ <- waitForTokenClear()
      _ <- assertResult(3)(fixture.tokenFetchCounter.get())
      _ = waitScheduler.shutdownNow()
    } yield succeed
  }

  it must "try again to fetch a new token in subsequent uploads if the previous fetch failed" in {
    //simulating that both upload requests fail similarly is sufficient
    val fixture = new TestFixture(LongTokenLifetime,false)
    val exceptionMsg1 = "testFailure1"
    val exceptionMsg2 = "testFailure2"

    for {
      _                   <- (assertResult(0, "Tokenfetchcounter should be initialized to zero before test")
                              (fixture.tokenFetchCounter.get()))
      firstUploadAttempt  <- fixture.toTest.upload(makeFakeReport).recover[Either[String,Unit]](
                                {case _:bfarm.BfarmUnavailableException => Left(exceptionMsg1)})
      _                   <- (assertResult(1, "Tokenfetch appearantly did not happen. It might be that the token" +
                              " clearing which formally happens asynchronously might not have executed. Mocking would" +
                              " need to be changed if should happen and be a problem.")
                              (fixture.tokenFetchCounter.get()))
      secondUploadAttempt <- fixture.toTest.upload(makeFakeReport).recover[Either[String,Unit]](
                                {case _:bfarm.BfarmUnavailableException => Left(exceptionMsg2)})
      _                   <- assertResult(2)(fixture.tokenFetchCounter.get())
    } yield {
      assert(firstUploadAttempt.isLeft,"If not left, the upload passed, which it shouldn't have")
      assertResult(exceptionMsg1)(firstUploadAttempt.left.getOrElse("expected failure"))
      assert(secondUploadAttempt.isLeft,"If not left, the upload passed, which it shouldn't have")
      assertResult(exceptionMsg2)(secondUploadAttempt.left.getOrElse("expected failure"))
    }
  }

  it must "fail the upload when the fetch of the token fails" in {
    val fixture = new TestFixture(LongTokenLifetime,false)
    recoverToSucceededIf[bfarm.BfarmUnavailableException] {
      fixture.toTest.upload(makeFakeReport)
    }
  }

  it must "signal a timeout of the upload request as BfarmUnavailableException" in {
    val fixture = new TestFixture(LongTokenLifetime,true,
      uploadFailure = Some(new java.util.concurrent.TimeoutException("Request timeout")))
    recoverToSucceededIf[bfarm.BfarmUnavailableException] {
      fixture.toTest.upload(makeFakeReport)
    }
  }

  it must "not signal other failures of the upload request as BfarmUnavailableException" in {
    val fixture = new TestFixture(LongTokenLifetime,true,
      uploadFailure = Some(new java.net.ConnectException("Connection refused")))
    recoverToSucceededIf[java.net.ConnectException] {
      fixture.toTest.upload(makeFakeReport)
    }
  }

  it must "return a successful future with error description if the upload fails" in {
    val fixture = new TestFixture(LongTokenLifetime,true,false)
    for {
      result <- fixture.toTest.upload(makeFakeReport)
    } yield {
      assert(result.isLeft, "If not left, the upload passed, which it shouldn't have")
      assertResult("420 errorVal: msgVal")(result.left.getOrElse(""))
    }
  }

  "Token" must "be deserializable from the JSON fields that sent from BfArM" in {
    //member names coincide with json fields and the object is built from them.
    // So we should ensure nobody changes field names
    import BfarmConnectorImpl.Token
    val testToken:Token = Token(
      "erztfuj",
      123465,
      9876,
      "khzhftgre",
      "bcvgfhjuz")
    val serializedToken = Json.toJson[Token](testToken)
    val deserializedToken = Json.fromJson[Token](serializedToken)

    assert(deserializedToken.isSuccess,"Serialization (or deserialization) failed")
    assertResult(testToken.access_token)(deserializedToken.get.access_token)
    assertResult(testToken.token_type)(deserializedToken.get.token_type)
    assertResult(testToken.scope)(deserializedToken.get.scope)
    assertResult(testToken.expires_in)(deserializedToken.get.expires_in)
    assertResult(testToken.refresh_expires_in)(deserializedToken.get.refresh_expires_in)
  }
}
