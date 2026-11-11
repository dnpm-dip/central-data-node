package de.dnpm.ccdn.connector


import scala.concurrent.{
  Future,
  ExecutionContext
}
import scala.concurrent.duration._
import scala.util.{
  Failure,
  Success
}
import cats.syntax.either._
import play.api.libs.json.{
  Json,
  JsValue,
  Reads
}
import play.api.libs.ws.{
  StandaloneWSClient => WSClient,
  StandaloneWSRequest => WSRequest
}
import play.api.libs.ws.DefaultBodyWritables._
import play.api.libs.ws.JsonBodyReadables._
import play.api.libs.ws.JsonBodyWritables._
import de.dnpm.dip.util.Logging
import de.dnpm.ccdn.core.bfarm
import bfarm.SubmissionReport

import java.util.concurrent.atomic.AtomicReference



final class BfarmConnectorProviderImpl extends bfarm.BfarmConnectorProvider
{
  override def getInstance: bfarm.BfarmConnector =
    BfarmConnectorImpl.instance
}

object BfarmConnectorImpl
{
  /**
   * Deserialization of the authentication to the BfArM
   */
  final case class Token
  (
    access_token: String,
    expires_in: Long,
    refresh_expires_in: Int,
    scope: String,
    token_type: String
  )

  object Token
  { 
    implicit val format: Reads[Token] =
      Json.reads[Token]
  }


  final case class Error
  (
    statusCode: Int,
    error: String,
    code: String,
    message: String
  )

  implicit val reads: Reads[Error] =
    Json.reads[Error]

  /**
   * Configuration container which is automatically loaded from ENV variables
   * or if not available from system properties
   */
  final case class Config
  (
    apiURL: String,
    authURL: String,
    clientId: String,
    clientSecret: String,
    timeout: Option[Int]
  )

  object Config
  { 
    lazy val instance =
      Config(
        Option(System.getenv("CCDN_BFARM_API_URL")).getOrElse(System.getProperty("ccdn.bfarm.api.url")),
        Option(System.getenv("CCDN_BFARM_AUTH_URL")).getOrElse(System.getProperty("ccdn.bfarm.auth.url")),
        Option(System.getenv("CCDN_BFARM_AUTH_CLIENT_ID")).getOrElse(System.getProperty("ccdn.bfarm.api.client.id")),
        Option(System.getenv("CCDN_BFARM_AUTH_CLIENT_SECRET")).getOrElse(System.getProperty("ccdn.bfarm.api.client.secret")),
        Option(System.getenv("CCDN_BFARM_API_TIMEOUT")).map(_.toInt)
      )
  }


  lazy val instance =
    new BfarmConnectorImpl(
      Config.instance,
      HttpClient.instance
    )

}


import BfarmConnectorImpl._


final class BfarmConnectorImpl
(
  private val config: Config,
  private val wsclient: WSClient
)
extends bfarm.BfarmConnector
with Logging
{

  import java.util.concurrent.Executors
  import java.util.concurrent.TimeUnit.SECONDS

  private val timeout =
    config.timeout.getOrElse(10) seconds

  private val executor =
    Executors.newSingleThreadScheduledExecutor

  /**
   * Contains the token to the BfArM until 5 seconds before it expires.
   * Not a Promise because unsetting a promise needs external securing against unsecure access.
   * Note that any kind of exception can be stored as reason for a failed future
   */
  private val tokenCache:AtomicReference[Future[Token]] =
    new AtomicReference(Future.failed(new TokenExpiredException))

  /**
   * Signals that a new fresh token should be fetched.
   */
  private case class TokenExpiredException() extends Exception

  /**
   * Scheduled during token fetch to clear an expired token
   */
  private val clearToken: Runnable = () => {
    log.debug("Clearing token")
    tokenCache.set(Future.failed(new TokenExpiredException))
  }


  private def fetchToken(implicit ec:ExecutionContext): Future[Token] = {

    log.info("Getting fresh API token")

    wsclient
      .url(config.authURL)
      .withRequestTimeout(timeout)
      .post(
        Map(
          "grant_type"    -> Seq("client_credentials"),
          "client_id"     -> Seq(config.clientId),
          "client_secret" -> Seq(config.clientSecret)
        )
      )
      .map(_.body[JsValue].as[Token])
      .andThen {
        case Success(tkn) =>
          // Schedule token removal after its expiration
          executor.schedule(clearToken, tkn.expires_in - 5, SECONDS)
        case Failure(t) =>
          // No stack trace: an unreachable BfArM is an expected condition, handled by the caller
          log.error(s"Failed to get BfArM API token: ${t.getMessage}")
      }
      .transform(identity, new bfarm.BfarmUnavailableException("Failed to get BfArM API token", _))
  }

  /**
   * @return A basic HTTP request to the given url, with valid authentication
   *         and request timeout (10 seconds if unconfigured)
   */
  private def request(
    url: String
  )(
    implicit ec: ExecutionContext
  ): Future[WSRequest] = {
    tokenCache.updateAndGet(curVal => curVal.recoverWith{
        case _ => fetchToken
      })
      .map(tkn =>
        wsclient.url(url)
          .withHttpHeaders("Authorization" -> s"${tkn.token_type} ${tkn.access_token}")
          .withRequestTimeout(timeout)
      )
  }

  /**
   * @return whether `t` or one of its causes is a request or connect timeout of the HTTP client
   */
  private def isTimeout(t: Throwable): Boolean =
    t match {
      case _: java.util.concurrent.TimeoutException
         | _: java.net.SocketTimeoutException
         | _: play.shaded.ahc.io.netty.channel.ConnectTimeoutException => true
      case _ => t.getCause != null && (t.getCause ne t) && isTimeout(t.getCause)
    }

  /**
   * Makes a postrequest to BfArM, sending the serialization of the given report
   * @return an eventually successful [[Future]] containing [[Unit]] if
   *         the upload worked, or a successful [[Future]] containing an error
   *         message with HTTP status code if the upload failed or was rejected
   */
  override def upload(
    report: SubmissionReport
  )(
    implicit ec: ExecutionContext
  ): Future[Either[String,Unit]] =
    for {
      req <- request(config.apiURL)

      _ = log.debug(s"Uploading SubmissionReport ${report.SubmittedCase.tan}")

      resp <- req.post(Json.toJson(report)).transform(
                identity,
                t => if (isTimeout(t)) new bfarm.BfarmUnavailableException("Upload to BfArM timed out", t) else t
              )

      result <- resp.status match {
        case 200 => Future.successful(().asRight)
        case _   =>
          val err = resp.body[JsValue].as[Error]
          clearToken.run()
          Future.successful(s"${err.statusCode} ${err.error}: ${err.message}".asLeft)
      }

    } yield result

}
