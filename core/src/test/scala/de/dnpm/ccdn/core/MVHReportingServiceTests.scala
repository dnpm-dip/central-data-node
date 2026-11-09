package de.dnpm.ccdn.core


import de.dnpm.ccdn.core.Encryptor.Encrypted
import de.dnpm.ccdn.core.dip.Report
import de.dnpm.ccdn.core.dip.Report.Status
import org.scalatest.flatspec.AsyncFlatSpec
import org.scalatest.matchers.must.Matchers._
import org.slf4j.LoggerFactory

import java.util.concurrent.{ConcurrentLinkedQueue, Executors}
import java.util.concurrent.atomic.AtomicInteger
import scala.jdk.CollectionConverters._
import scala.concurrent.ExecutionContext
import java.time.{Clock, Instant, LocalDateTime, ZoneOffset}
import scala.collection.mutable.ListBuffer
import scala.concurrent.Future
import de.dnpm.dip.coding.{Code, Coding}
import de.dnpm.dip.model.{HealthInsurance, Id, Patient, Site}
import de.dnpm.dip.service.mvh.MVHService.DeletionEvent
import de.dnpm.dip.service.mvh.Submission.Type
import de.dnpm.dip.service.mvh.{Consent, TransferTAN, UseCase}
import play.api.libs.json.{JsValue, Json}



// Fakes only implement the methods the respective test needs, the rest is left as ???
//noinspection NotImplementedCode
final class MVHReportingServiceTests extends AsyncFlatSpec
{
  override implicit def executionContext: ExecutionContext =
    ExecutionContext.fromExecutor(Executors.newFixedThreadPool(50))
  private val log = LoggerFactory.getLogger(MVHReportingServiceTests.super.getClass)

  behavior of "MVHReportingService"

  val fakeDipConnector = new FakeDIPConnector
  val fakeBfarmConnector = new FakeBfarmConnector

  val service =
    new MVHReportingService(
      Config.instance,
      ReportRepository.getInstance.get,
      fakeDipConnector,
      fakeBfarmConnector,
      new FakeLongTermStore,
      new FakeEncryptor
    )

  private val sites = Config.instance.sites.keys.toSeq

  private val timestamp = Instant.parse("2026-04-30T12:00:00Z")

  it must "handle multiple uploads from every DIP node in one go" in {
    log.info("FakeDipConnector sending "+fakeDipConnector.nSubmissions+ " submissions per site")
    for {

      responseLog <- Future.successful(new ConcurrentLinkedQueue[ResponsivityReport])
      validSites <- service.getApiCompatibleDipSites(responseLog)
      _ <- if (service.pollingQueue.exists(_.status == Status.SubmittedToBfarm)) service.confirmReportsToSource(validSites,responseLog) else Future.unit
      _ <- service.pollReports(validSites,responseLog)
      _ <- service.backupSubmissions(validSites,responseLog)
      _ = service.backupReports()
      _ <- service.uploadReportsToBfarm()
      _ <- service.confirmReportsToSource(validSites,responseLog)
      _ = service.flushReportQueue()
      _ <- service.syncDeletions(validSites,responseLog)

    } yield service.pollingQueue.entries(_ => true) must be (empty)
  }

  // Helper to create a DipConnector that returns a fixed version string and empty reports
  private def connectorReturningVersion(version: String) = new dip.DipConnector {
    override def getApiVersion(site: Code[Site])(implicit env: ExecutionContext)
    : Future[Either[String, String]] =
      Future.successful(Right(version))
    override def submissionReports(site: Code[Site], useCase: UseCase.Value, filter: Report.Filter)
        (implicit ec: ExecutionContext): Future[Either[String, Seq[Report]]] =
      Future.successful(Right(Seq.empty))
    override def confirmSubmitted(report: Report)(implicit ec: ExecutionContext)
    : Future[Either[String, Report]] =
      Future.successful(Right(report))

    override def deletionEvents(site: Code[Site], useCase: UseCase.Value, since: Option[LocalDateTime])
        (implicit ec: ExecutionContext): Future[Either[String, Seq[DeletionEvent]]] =
      Future.successful(Right(Seq.empty))

    override def downloadSubmission(report: Report)(implicit env: ExecutionContext): Future[Either[String, JsValue]] = ???
  }

  it must "record Responsivity.success for every reachable site in conductPollingCycle and capture the correct timestamp" in {
    // Responsivity reflects connectivity (Right response), not version acceptance.
    // Any version yields success before the cutover date.
    val fixedInstant = Instant.parse("2026-04-30T12:00:00Z")

    val capturedReports = ListBuffer.empty[ResponsivityReport]
    val capturingReporter = new LongTermStore {
      override def writeSiteAvailabilityReports(reports: Iterable[ResponsivityReport]): Unit =
        capturedReports ++= reports

      override def backupReport(report: Report, content: => Encrypted): Either[String, Unit] = ???
      override def backupSubmission(report: Report, content: => Encrypted): Either[String, Unit] = ???
      override def backupDeletion(site: Coding[Site], usecase: UseCase.Value,
                                  deletionEvent: DeletionEvent, content: => Encrypted): Either[String, Unit] = ???
      override def applyDeletion(site: Coding[Site], usecase: UseCase.Value,
                                 deletionEvent: DeletionEvent, content: => Encrypted): Either[String, Unit] = ???
      override def backupForQuarterReport(report: Report): Either[String, Unit] = ???
    }

    val testService = new MVHReportingService(
      Config.instance,
      FakeReportRepository(),
      connectorReturningVersion("0.9.0"),
      fakeBfarmConnector,
      capturingReporter,
      new FakeEncryptor
    )
    testService.clock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    for {
      _ <- testService.conductReportingWorkflow()
    } yield {
      capturedReports must not be empty
      assert(capturedReports.forall(_.timestamp == fixedInstant))
      assert(capturedReports.forall(_.responsivity == Responsivity.success))
    }
  }

  it must "include all reachable sites as valid before the version-check cutover date, regardless of version" in {
    val preCutover = Instant.parse("2026-05-31T23:59:59Z")
    val testService = new MVHReportingService(
      Config.instance, FakeReportRepository(), connectorReturningVersion("0.9.0"),
      fakeBfarmConnector, new FakeLongTermStore, new FakeEncryptor
    )
    testService.clock = Clock.fixed(preCutover, ZoneOffset.UTC)

    testService.getApiCompatibleDipSites(new ConcurrentLinkedQueue()).map { validSites =>
      assertResult(Config.instance.sites.size)(validSites.size)
    }
  }

  it must "include sites with a 1.3.x version as valid on and after the cutover date" in {
    val onCutover = Instant.parse("2026-06-01T00:00:00Z")
    val testService = new MVHReportingService(
      Config.instance,
      FakeReportRepository(),
      connectorReturningVersion("1.3.0-RELEASE_5"),
      fakeBfarmConnector,
      new FakeLongTermStore,
      new FakeEncryptor
    )
    testService.clock = Clock.fixed(onCutover, ZoneOffset.UTC)

    testService.getApiCompatibleDipSites(new ConcurrentLinkedQueue()).map { validSites =>
      assertResult(Config.instance.sites.size)(validSites.size)
    }
  }

  it must "exclude sites with a 1.2.x version from valid sites on and after the cutover date" in {
    val onCutover = Instant.parse("2026-06-01T00:00:00Z")
    val testService = new MVHReportingService(
      Config.instance,
      FakeReportRepository(),
      connectorReturningVersion("1.2.4-BETA5-HOTFIX#133742"),
      fakeBfarmConnector,
      new FakeLongTermStore,
      new FakeEncryptor
    )
    testService.clock = Clock.fixed(onCutover, ZoneOffset.UTC)

    testService.getApiCompatibleDipSites(new ConcurrentLinkedQueue()).map { validSites =>
      validSites must be(empty)
    }
  }

  it must "produce Responsivity.mixedSuccess when version check succeeds but data requests fail" in {
    val preCutover = Instant.parse("2026-04-30T12:00:00Z")

    val failingDataConnector = new dip.DipConnector {
      override def getApiVersion(site: Code[Site])(implicit env: ExecutionContext)
      :Future[Either[String, String]] =
        Future.successful(Right("1.3.0"))
      override def submissionReports(site: Code[Site], useCase: UseCase.Value,
                                     filter: Report.Filter)
          (implicit ec: ExecutionContext): Future[Either[String, Seq[Report]]] =
        Future.successful(Left("simulated data request failure"))
      override def confirmSubmitted(report: Report)(implicit ec: ExecutionContext)
      : Future[Either[String, Report]] =
        Future.successful(Right(report))

      override def deletionEvents(site: Code[Site], useCase: UseCase.Value, since: Option[LocalDateTime])
          (implicit ec: ExecutionContext): Future[Either[String, Seq[DeletionEvent]]] =
        Future.successful(Right(Seq.empty))

      override def downloadSubmission(report: Report)(implicit env: ExecutionContext): Future[Either[String, JsValue]] = ???
    }

    val capturedResponsivityReports = ListBuffer.empty[ResponsivityReport]
    val capturingReporter = new LongTermStore {
      override def writeSiteAvailabilityReports(reports: Iterable[ResponsivityReport]): Unit =
        capturedResponsivityReports ++= reports

      override def backupReport(report: Report, content: => Encrypted): Either[String, Unit] = ???
      override def backupSubmission(report: Report, content: => Encrypted): Either[String, Unit] = ???

      override def backupForQuarterReport(report: Report): Either[String, Unit] = ???

      override def backupDeletion(site: Coding[Site], usecase: UseCase.Value,
                                  deletionEvent: DeletionEvent, content: => Encrypted): Either[String, Unit] = ???
      override def applyDeletion(site: Coding[Site], usecase: UseCase.Value,
                                 deletionEvent: DeletionEvent, content: => Encrypted): Either[String, Unit] = ???
    }

    val testService = new MVHReportingService(
      Config.instance,
      FakeReportRepository(),
      failingDataConnector,
      fakeBfarmConnector,
      capturingReporter,
      new FakeEncryptor
    )
    testService.clock = Clock.fixed(preCutover, ZoneOffset.UTC)

    for {
      _ <- testService.conductReportingWorkflow()
    } yield {
      val expectedSites = Config.instance.sites.keys.toSet
      //conductReportingWorkflow would have created more than one report, but
      // they would be coalesced into one each
      capturedResponsivityReports.map(_.site).toSet mustEqual expectedSites
      assert(capturedResponsivityReports
        .forall(_.responsivity == Responsivity.mixedSuccess))
    }
  }

  it must "coalesce versionString: pick the version if any report for the site has one" in {
    val site = sites.head
    val version = "1.3.0"
    val reports = ListBuffer(
      ResponsivityReport(site, Responsivity.success, timestamp, Some(version)),
      ResponsivityReport(site, Responsivity.failure, timestamp, None)
    )
    val coalesced = service.coalesceResponsivityReports(reports)
    Future.successful {
      assert(coalesced.exists(_.versionString.contains(version)))
    }
  }

  it must "coalesce versionString: report None if no report for the site had one" in {
    val site = sites.head
    val reports = ListBuffer(
      ResponsivityReport(site, Responsivity.failure, timestamp, None),
      ResponsivityReport(site, Responsivity.failure, timestamp, None)
    )
    val coalesced = service.coalesceResponsivityReports(reports)
    Future.successful {
      assert(coalesced.forall(_.versionString.isEmpty))
    }
  }

  it must "coalesce timestamp: pick the latest of the site's reports" in {
    val site = sites.head
    val later = timestamp.plusSeconds(30)
    val reports = ListBuffer(
      ResponsivityReport(site, Responsivity.success, later),
      ResponsivityReport(site, Responsivity.failure, timestamp)
    )
    val coalesced = service.coalesceResponsivityReports(reports)
    Future.successful {
      coalesced.map(_.timestamp) mustBe List(later)
    }
  }

  it must " not process more submissions simultaneously than it has threads (non-deterministic)" in {
    //configure bfarmconnecteor to halt for 100 msec during upload

    log.info("FakeDipConnector sending "+fakeDipConnector.nSubmissions+ " submissions per site")
    fakeDipConnector.confirmationsTakeTime = true
    fakeDipConnector.maxSimultaneousConfirmationWaits.set(0)

    // testing setup has 39 clinic-usecases, so there can be no less than 39 uploads to run
    val expectedNumReports = Config.instance.sites
      .flatMap(it => it._2.useCases).size * fakeDipConnector.nSubmissions
    //have more reports overall than nThreads
    assert(expectedNumReports > service.nSimultaneousSubmissionConfirmations,
      "Setup assertion 1 failed")

    //run
    for{

      _ <- service.pollReports(sites, new ConcurrentLinkedQueue())

      _ <- service.uploadReportsToBfarm()

      _ <- service.confirmReportsToSource(sites, new ConcurrentLinkedQueue())

    } yield{

      assertResult(service.nSimultaneousSubmissionConfirmations)(
        fakeDipConnector.maxSimultaneousConfirmationWaits.get())
    }
  }

  it must "not download more submissions simultaneously than the download batch size" in {
    val batchSize = 4
    val downloadDurationMsec = 1000L
    val site = sites.head

    // Mocks a DIP node whose download connections each stay open for 1 second
    // and records the maximum number of simultaneously open connections
    val nOpenDownloads = new AtomicInteger(0)
    val maxSimultaneousDownloads = new AtomicInteger(0)
    val nDownloads = new AtomicInteger(0)
    val countingConnector = new dip.DipConnector {
      override def getApiVersion(site: Code[Site])(implicit env: ExecutionContext)
      : Future[Either[String, String]] = ???
      override def submissionReports(site: Code[Site], useCase: UseCase.Value, filter: Report.Filter)
          (implicit ec: ExecutionContext): Future[Either[String, Seq[Report]]] = ???
      override def confirmSubmitted(report: Report)(implicit ec: ExecutionContext)
      : Future[Either[String, Report]] = ???
      override def deletionEvents(site: Code[Site], useCase: UseCase.Value, since: Option[LocalDateTime])
          (implicit ec: ExecutionContext): Future[Either[String, Seq[DeletionEvent]]] = ???

      override def downloadSubmission(report: Report)(implicit env: ExecutionContext)
      : Future[Either[String, JsValue]] =
        Future {
          val nOpen = nOpenDownloads.incrementAndGet()
          maxSimultaneousDownloads.accumulateAndGet(nOpen, Math.max)
          Thread.sleep(downloadDurationMsec)
          nOpenDownloads.decrementAndGet()
          nDownloads.incrementAndGet()
          Right(Json.obj("tan" -> report.id.value))
        }(env)
    }

    def report(tan: String) =
      Report(
        Id[TransferTAN](tan),
        LocalDateTime.of(2026, 7, 1, 12, 0),
        Id[Patient]("42"),
        None,
        Status.Unsubmitted,
        Coding[Site](site.value),
        UseCase.MTB,
        Type.Initial,
        None, None, None,
        HealthInsurance.Type.GKV,
        Some(Map(Consent.Category.ModelProject -> true)),
        None, None
      )

    // Enough reports for several batches
    val nReports = 3 * batchSize
    val queue = FakeReportRepository()
    queue.saveIfAbsent((1 to nReports).map(i => report(s"tan-$i")))

    val testService = new MVHReportingService(
      Config.instance,
      queue,
      countingConnector,
      fakeBfarmConnector,
      new FakeLongTermStore {
        override def backupSubmission(report: Report, content: => Encrypted): Either[String, Unit] =
          Right(())
      },
      new FakeEncryptor
    ) {
      override private[core] val nSimultaneousSubmissionDownloads: Int = batchSize
    }

    for {
      _ <- testService.backupSubmissions(Seq(site), new ConcurrentLinkedQueue())
    } yield {
      assertResult(nReports, "Setup assertion failed: not all submissions were downloaded")(nDownloads.get)
      assert(maxSimultaneousDownloads.get <= batchSize)
    }
  }

  it must "back up submission and report before uploading to BfArM and confirming to the source" in {
    val site = sites.head
    // Records the order of the steps per TAN
    val steps = new ConcurrentLinkedQueue[(String, String)]

    def report(tan: String, mvhConsent: Boolean) =
      Report(
        Id[TransferTAN](tan),
        LocalDateTime.of(2026, 7, 1, 12, 0),
        Id[Patient]("42"),
        None,
        Status.Unsubmitted,
        Coding[Site](site.value),
        UseCase.MTB,
        Type.Initial,
        None, None, None,
        HealthInsurance.Type.GKV,
        Some(Map(Consent.Category.ModelProject -> mvhConsent)),
        None, None
      )
    val consented    = report("consented", mvhConsent = true)
    val notConsented = report("not-consented", mvhConsent = false)
    val failing      = report("failing-download", mvhConsent = true)

    val connector = new FakeDIPConnector {
      override def submissionReports(site: Code[Site], useCase: UseCase.Value, filter: Report.Filter)
          (implicit ec: ExecutionContext): Future[Either[String, Seq[Report]]] =
        Future.successful(Right(Seq.empty))
      override def confirmSubmitted(report: Report)(implicit ec: ExecutionContext)
      : Future[Either[String, Report]] = {
        steps.add(report.id.value -> "confirm")
        Future.successful(Right(report))
      }
      override def downloadSubmission(report: Report)(implicit env: ExecutionContext)
      : Future[Either[String, JsValue]] =
        Future.successful(
          if (report.id == failing.id) Left("simulated deleted submission")
          else Right(Json.obj("tan" -> report.id.value))
        )
    }
    val bfarmConnector = new FakeBfarmConnector {
      override def upload(report: bfarm.SubmissionReport)(implicit ec: ExecutionContext)
      : Future[Either[String, Unit]] = {
        steps.add(report.SubmittedCase.tan.value -> "upload")
        Future.successful(Right(()))
      }
    }
    val store = new FakeLongTermStore {
      override def backupSubmission(report: Report, content: => Encrypted): Either[String, Unit] = {
        steps.add(report.id.value -> "backupSubmission")
        Right(())
      }
      override def backupReport(report: Report, content: => Encrypted): Either[String, Unit] = {
        steps.add(report.id.value -> "backupReport")
        Right(())
      }
    }

    val queue = FakeReportRepository()
    queue.saveIfAbsent(Seq(consented, notConsented, failing))
    val testService = new MVHReportingService(
      Config.instance, queue, connector, bfarmConnector, store, new FakeEncryptor
    )

    def stepsOf(r: Report) = steps.asScala.collect { case (tan, step) if tan == r.id.value => step }.toList

    testService.conductReportingWorkflow().map { _ =>
      stepsOf(consented) mustBe List("backupSubmission", "backupReport", "upload", "confirm")
      stepsOf(notConsented) mustBe List("upload", "confirm")
      // Without a backup, the report must neither be submitted to BfArM nor confirmed
      stepsOf(failing) mustBe empty
      queue.entries(_ => true).map(r => r.id -> r.status) must contain only (failing.id -> Status.Unsubmitted)
    }
  }

  it must "only confirm reports of sites that passed the availability check" in {
    val availableSite   = sites.head
    val unavailableSite = sites(1)
    val confirmed = new ConcurrentLinkedQueue[String]

    def report(tan: String, site: Code[Site]) =
      Report(
        Id[TransferTAN](tan),
        LocalDateTime.of(2026, 7, 1, 12, 0),
        Id[Patient]("42"),
        None,
        Status.SubmittedToBfarm,
        Coding[Site](site.value),
        UseCase.MTB,
        Type.Initial,
        None, None, None,
        HealthInsurance.Type.GKV,
        None, None, None
      )
    val ofAvailable   = report("available", availableSite)
    val ofUnavailable = report("unavailable", unavailableSite)

    val connector = new FakeDIPConnector {
      override def confirmSubmitted(report: Report)(implicit ec: ExecutionContext)
      : Future[Either[String, Report]] = {
        confirmed.add(report.id.value)
        Future.successful(Right(report))
      }
    }

    val queue = FakeReportRepository()
    queue.saveIfAbsent(Seq(ofAvailable, ofUnavailable))
    val testService = new MVHReportingService(
      Config.instance, queue, connector, fakeBfarmConnector, new FakeLongTermStore, new FakeEncryptor
    )

    testService.confirmReportsToSource(Seq(availableSite), new ConcurrentLinkedQueue()).map { _ =>
      confirmed.asScala.toList mustBe List(ofAvailable.id.value)
      // The unconfirmed report must remain in the queue, to be confirmed in a later cycle
      queue.entries(_.status == Status.SubmittedToBfarm).map(_.id) must contain only ofUnavailable.id
    }
  }

  it must "defer the remaining uploads to BfArM once BfArM is unavailable" in {
    def report(tan: String) =
      Report(
        Id[TransferTAN](tan),
        LocalDateTime.of(2026, 7, 1, 12, 0),
        Id[Patient]("42"),
        None,
        Status.ReportBackedup,
        Coding[Site](sites.head.value),
        UseCase.MTB,
        Type.Initial,
        None, None, None,
        HealthInsurance.Type.GKV,
        Some(Map(Consent.Category.ModelProject -> true)),
        None, None
      )

    // The first upload is rejected, the second finds BfArM unavailable
    val nUploadAttempts = new AtomicInteger(0)
    val connector = new FakeBfarmConnector {
      override def upload(report: bfarm.SubmissionReport)(implicit ec: ExecutionContext)
      : Future[Either[String, Unit]] =
        if (nUploadAttempts.incrementAndGet() == 1) Future.successful(Left("rejected"))
        else Future.failed(new bfarm.BfarmUnavailableException("simulated", new Exception("timeout")))
    }

    val queue = FakeReportRepository()
    queue.saveIfAbsent((1 to 5).map(i => report(s"tan-$i")))
    val testService = new MVHReportingService(
      Config.instance, queue, fakeDipConnector, connector, new FakeLongTermStore, new FakeEncryptor
    )

    testService.uploadReportsToBfarm().map { _ =>
      nUploadAttempts.get mustBe 2
      queue.entries(_.status == Status.ReportBackedup).size mustBe 5
    }
  }

  it must "only remove reports from the queue that were stored for the quarter report" in {
    def report(tan: String) =
      Report(
        Id[TransferTAN](tan),
        LocalDateTime.of(2026, 7, 1, 12, 0),
        Id[Patient]("42"),
        None,
        Status.ConfirmedToSource,
        Coding[Site](sites.head.value),
        UseCase.MTB,
        Type.Initial,
        None, None, None,
        HealthInsurance.Type.GKV,
        None, None, None
      )
    val stored = report("stored")
    val failing = report("failing")

    val queue = FakeReportRepository()
    queue.saveIfAbsent(Seq(stored, failing))
    val testService = new MVHReportingService(
      Config.instance,
      queue,
      fakeDipConnector,
      fakeBfarmConnector,
      new FakeLongTermStore {
        override def backupForQuarterReport(report: Report): Either[String, Unit] =
          if (report.id == failing.id) Left("simulated storage failure") else Right(())
      },
      new FakeEncryptor
    )

    testService.flushReportQueue()

    Future.successful {
      queue.entries(_ => true).map(_.id) must contain only failing.id
    }
  }

  it must "recognize versions supporting the deletion endpoint" in {
    Future.successful {
      service.supportsDeletionEndpoint("1.3.2") mustBe true
      service.supportsDeletionEndpoint("1.3.10") mustBe true
      service.supportsDeletionEndpoint("1.4.0") mustBe true
      service.supportsDeletionEndpoint("2.0.0-SNAPSHOT") mustBe true
      service.supportsDeletionEndpoint("1.3.1") mustBe false
      service.supportsDeletionEndpoint("1.2.9") mustBe false
      service.supportsDeletionEndpoint("0.9.0") mustBe false
      service.supportsDeletionEndpoint("1.3") mustBe false
    }
  }

  it must "only query DeletionEvents of sites whose version supports the deletion endpoint" in {
    val queriedSites = new ConcurrentLinkedQueue[Code[Site]]
    val connector = new FakeDIPConnector {
      override def deletionEvents(site: Code[Site], useCase: UseCase.Value, since: Option[LocalDateTime])
          (implicit ec: ExecutionContext): Future[Either[String, Seq[DeletionEvent]]] = {
        queriedSites.add(site)
        Future.successful(Right(Seq.empty))
      }
    }
    val testService = new MVHReportingService(
      Config.instance, FakeReportRepository(), connector, fakeBfarmConnector,
      new FakeLongTermStore, new FakeEncryptor
    )
    val Seq(updated, outdated, withoutVersion) = sites.take(3)
    val responseLog = new ConcurrentLinkedQueue[ResponsivityReport]
    responseLog.add(ResponsivityReport(updated, Responsivity.success, timestamp, Some("1.3.2")))
    responseLog.add(ResponsivityReport(outdated, Responsivity.success, timestamp, Some("1.3.1")))
    responseLog.add(ResponsivityReport(withoutVersion, Responsivity.failure, timestamp))

    testService.syncDeletions(Seq(updated, outdated, withoutVersion), responseLog).map { _ =>
      queriedSites.asScala.toSet mustBe Set(updated)
      responseLog.asScala.count(_.responsivity == Responsivity.failure) mustBe 1
    }
  }
}
