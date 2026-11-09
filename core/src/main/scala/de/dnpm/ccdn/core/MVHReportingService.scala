package de.dnpm.ccdn.core


import cats.syntax.either._
import cats.syntax.traverse._
import de.dnpm.ccdn.core.bfarm.{BfarmConnector, BfarmUnavailableException}
import de.dnpm.ccdn.core.dip.Report.{Filter, Status}
import de.dnpm.ccdn.core.dip.{DipConnector, Report}
import de.dnpm.dip.coding.{Code, Coding}
import de.dnpm.dip.model.{NGSReport, Site}
import de.dnpm.dip.service.mvh.MVHService.DeletionEvent
import de.dnpm.dip.util.Logging

import java.time.temporal.ChronoUnit
import java.time.{Clock, Instant, LocalDate, LocalTime}
import java.util.concurrent.{ConcurrentLinkedQueue, Executors, ScheduledExecutorService, TimeUnit, Future => JavaFuture}
import scala.concurrent.duration.Duration
import scala.concurrent.{Await, ExecutionContext, Future}
import scala.jdk.CollectionConverters.CollectionHasAsScala
import scala.util.{Failure, Success}
import scala.util.control.NonFatal
import play.api.libs.json.Json




object MVHReportingService extends Logging
{
  import scala.concurrent.ExecutionContext.Implicits.global

  private[core] lazy val service =
    new MVHReportingService(
      Config.instance,
      ReportRepository.getInstance.get,
      dip.DipConnector.getInstance.get,
      bfarm.BfarmConnector.getInstance.get,
      LongTermStore.getInstance.get,
      Encryptor.getInstance.get
    )

  /**
   * Entrypoint of the deployment for the JVM (see entrypoint.sh)
   */
  def main(args: Array[String]): Unit = {

    // Loading the service validates the configuration of all its components. On failure,
    // exit explicitly, since components loaded before (e.g. the DipConnector's HTTP client)
    // may have started non-daemon threads that would otherwise keep the JVM running
    try {
      val _ = service
    } catch {
      case NonFatal(t) =>
        log.error(s"Invalid configuration, MVH Reporting service not started: ${t.getMessage}", t)
        System.exit(1)
    }

    Runtime.getRuntime.addShutdownHook(
      new Thread {
        override def run(): Unit = {
          println("Shutting down MVH Reporting service...")
          service.stop()
        }
      }
    )

    service.start()
  }

}


class MVHReportingService
(
  config: Config,
  private[core] val pollingQueue: ReportRepository,
  private[core] val dipConnector: DipConnector,
  private[core] val bfarmConnector: BfarmConnector,
  private[core] val longTermStore: LongTermStore,
  private[core] val encryptor: Encryptor
)(
  implicit ec: ExecutionContext
)
extends Logging
with BatchingUtil
{
  /**
   * Serves local time. Abstracted for the purpose of unit tests
   */
  private[core] var clock: Clock = Clock.systemUTC()

  private[core] val deletionEventService: DeletionEventService =
    new DeletionEventService(config, dipConnector)

  /**
   * Executes the runnables in [[pollingTask]] and [[deletionTask]] in regular intervals.
   * Being single-threaded, it ensures both workflows never run concurrently
   */
  private val pollingExecutor: ScheduledExecutorService =
    Executors.newSingleThreadScheduledExecutor


  /**
   * Regularly queries DIP sites for new submissions ([[pollReports]]), backs them
   * up ([[backupSubmissions]], [[backupReports]]), uploads them to BfArM
   * ([[uploadReportsToBfarm]]) and sends a confirmation to dip sites
   * ([[confirmReportsToSource]]). The interval is retrieved from [[config#polling]]
   *
   * Before polling for new reports, the [[pollingQueue]] is checked for preexisting
   * unconfirmed items, which are confirmed before polling for new items in [[pollReports]]
   *
   * The state of this process is stored in the [[pollingQueue]] and in the
   * [[Report.status]] of it's items.
   *
   * Managed by [[pollingExecutor]]
   */
  private[core] var pollingTask: Option[JavaFuture[_]] = None

  /**
   * Regularly queries DIP sites for [[DeletionEvent]]s and applies them to the
   * backups ([[conductDeletionWorkflow]]). The interval is retrieved from
   * [[config#deletionEventPolling]].
   *
   * Managed by [[pollingExecutor]]
   */
  private[core] var deletionTask: Option[JavaFuture[_]] = None

  private val toSeconds =
    Map(
      TimeUnit.SECONDS -> 1,
      TimeUnit.MINUTES -> 60,
      TimeUnit.HOURS   -> 3600,
      TimeUnit.DAYS    -> 86400,
    )

  def start(): Unit = {

    log.info("Starting MVH Reporting service")
    log.info(s"Active Use Cases: ${config.activeUseCases.mkString(", ")}")
    log.info(s"Active sites: ${config.sites.keys.toList.sortBy(_.value).mkString(", ")}")

    val period =
      config.polling.period*toSeconds(config.polling.timeUnit)

    val delay =
      config.polling.startTime
        .map(ChronoUnit.SECONDS.between(LocalTime.now,_))
        .collect {
          case delta if delta >= 0            => delta
          case delta if (86400 % period == 0) => period - (math.abs(delta) % period) 
          case delta                          => delta + 86400
        }
        .getOrElse(0L)  

    log.info(s"Scheduling report polling to start in $delay s with $period s period")   


    pollingTask =
      Some(
        pollingExecutor.scheduleAtFixedRate(
          () => try {
            Await.result(conductReportingWorkflow(), Duration(45, TimeUnit.MINUTES))
          } catch {
            case _: java.util.concurrent.TimeoutException =>
              log.error("Reporting workflow did not complete within the 45-minute timeout")
          },
          delay,
          period,
          TimeUnit.SECONDS
        )
      )

    val deletionPeriod =
      config.deletionEventPolling.period*toSeconds(config.deletionEventPolling.timeUnit)

    log.info(s"Scheduling deletion event polling to start in $delay s with $deletionPeriod s period")

    deletionTask =
      Some(
        pollingExecutor.scheduleAtFixedRate(
          () => try {
            Await.result(conductDeletionWorkflow(), Duration(45, TimeUnit.MINUTES))
          } catch {
            case _: java.util.concurrent.TimeoutException =>
              log.error("Deletion workflow did not complete within the 45-minute timeout")
          },
          delay,
          deletionPeriod,
          TimeUnit.SECONDS
        )
      )
  }

  /**
   * The functions in the [[DipConnector]] that communicate with external sites
   * return a report about connectivity. To end up with a single report per site
   * per attempt, this function coalesces the information collected in.
   * [[conductReportingWorkflow]]. The coalesced report carries the latest timestamp
   * of the site's reports, i.e. the time of the last communication attempt.
   * @param responseLog collected base data
   * @return one report per site
   */
  private[core] def coalesceResponsivityReports(responseLog: Iterable[ResponsivityReport]) =
    responseLog
      .groupBy(_.site)
      .map { case (site, reports) =>
        val responsivity =
          if (reports.forall(_.responsivity == Responsivity.success))
            Responsivity.success
          else if (reports.forall(_.responsivity == Responsivity.failure))
            Responsivity.failure
          else
            Responsivity.mixedSuccess
        //strictly speaking this picks a random version string, but that
        // shouldn't be an issue, because only the one request to
        // getApiCompatibleDipSites would return a ResponsivityReport with a
        // version and all version info should be consistent anyway
        val version = reports.flatMap(_.versionString).headOption
        ResponsivityReport(site, responsivity, reports.map(_.timestamp).max, version)
      }

  /**
   * Executes one full cycle of the reporting workflow: checks site API versions,
   * drains any pre-existing queue entries, polls new reports, uploads them to
   * BfArM, and confirms back. Logs responsivity via [[LongTermStore]].
   * All persistence operations share one session, see [[LongTermStore.withSession]]
   */
  private[core] def conductReportingWorkflow(): Future[Unit] = {

    log.info(s"Conducting scheduled reporting workflow " +
      s"${if (pollingQueue.exists(_ => true)) "with" else "without"} " +
      s"preexisting items in the queue")

    //responseLog stores notes about how well a site could be communicated with.
    // checkSiteApiVersion will store a success item for every site that was
    // available, so it is sufficient for the other functions to merely report
    // failures. The endresult is reduced into a single value per site after the for loop.
    longTermStore.withSession { persistence => for {
      responseLog <- Future.successful(new ConcurrentLinkedQueue[ResponsivityReport])
      validSites <- getApiCompatibleDipSites(responseLog)
      // Start by draining confirmations remaining in the report queue (in case the
      // service had been interrupted), in order to avoid polling them again
      _ <- if (pollingQueue.exists(_.status == Status.SubmittedToBfarm))
              confirmReportsToSource(validSites,responseLog)
           else
              Future.unit
      _ <- pollReports(validSites,responseLog)
      // Back up before submitting to BfArM and confirming to the source DIP node,
      // which may delete the submission once it has been confirmed
      _ <- backupSubmissions(validSites,responseLog,persistence)
      _ = backupReports(persistence)
      _ <- uploadReportsToBfarm()
      //TODO sicherstellen, dass das alles hier auch dann funktioniert, wenn der zKDK wieder auf multiUsecase gestellt wird. Der Usecase sollte zum sitecode immer mitgegeben werden.
      _ <- confirmReportsToSource(validSites,responseLog)
      _ = flushReportQueue(persistence)
    } yield {
      persistence.writeSiteAvailabilityReports(
        coalesceResponsivityReports(responseLog.asScala))
      log.debug("Reporting workflow completed")
    }}
  }

  /**
   * Executes one full cycle of the deletion workflow: checks site API versions
   * and applies all [[DeletionEvent]]s since the last cycle via [[syncDeletions]].
   * Unlike [[conductReportingWorkflow]], no responsivity is logged.
   * All persistence operations share one session, see [[LongTermStore.withSession]]
   */
  private[core] def conductDeletionWorkflow(): Future[Unit] = {

    log.info("Conducting scheduled deletion workflow")

    longTermStore.withSession { persistence => for {
      // Only used to pass the sites' API versions on to syncDeletions, not persisted
      versionLog <- Future.successful(new ConcurrentLinkedQueue[ResponsivityReport])
      validSites <- getApiCompatibleDipSites(versionLog)
      _ <- syncDeletions(validSites,versionLog,persistence)
    } yield log.debug("Deletion workflow completed")
    }
  }

  def stop(): Unit = {
    log.info("Stopping MVH Reporting service")

    // Gracefully stop pollingTask and deletionTask, if running
    pollingTask.foreach(_ cancel false)
    deletionTask.foreach(_ cancel false)

    log.debug("Finished stopping MVH Reporting service")
  }

  /**
   * Converts the submission report (reporting a genome sequencing and asking
   * for reimbursement) as it comes from the DIP node (in [[pollReports]]) into
   * a report that will be transmitted to the BfArM (in [[uploadReportsToBfarm]])
   */
  private val BfarmReport: Report => bfarm.SubmissionReport = {

    import NGSReport.Type._
    import bfarm.SubmissionReport.DiseaseType._
    import de.dnpm.bfarm.model.base.LibraryType
    import de.dnpm.dip.service.mvh.UseCase._

    report => bfarm.SubmissionReport(
      report.createdAt.toLocalDate,
      report.`type`,
      report.id,
      config.submitterId(report.site.code),
      config.dataNodeIds(report.useCase),
      report.useCase match {
        case MTB => Oncological
        case RD  => Rare
      },
      report.sequencingType.collect {
        case GenomeLongRead  => LibraryType.WGSLr
        case GenomeShortRead => LibraryType.WGS
        case Exome           => LibraryType.WES
        case Panel           => LibraryType.Panel
      }
      .getOrElse(LibraryType.None),
      report.healthInsuranceType
    )
  }


  private val versionCutoverDate: LocalDate = LocalDate.of(2026, 6, 1)
  private val versionPattern = raw"(\d+)\.(\d+)\..*".r
  private val isSiteApiVersionSupported: String => Boolean = {
    case versionPattern(major, minor) =>
      LocalDate.now(clock).isBefore(versionCutoverDate) ||
        (major.toInt > 1 || (major.toInt == 1 && minor.toInt >= 3))
    case version =>
      log.warn(s"Version string '$version' does not match expected pattern '<number>.<number>.<anything>'")
      false
  }

  /**
   *
   * @param availabilityBuffer used to collect information on how well a site
   *                           could be communicated with. This function should
   *                           store a value for every site in [[config.sites]],
   *                           either [[Responsivity.failure]] or
   *                           [[Responsivity.success]]
   * @return a list of sites that responded with an API version code that is
   *         supported by the MVH network.
   */
  private[core] def getApiCompatibleDipSites(availabilityBuffer:ConcurrentLinkedQueue[ResponsivityReport])
  : Future[Seq[Code[Site]]] = {
    Future.traverse(config.sites.keys.toSeq) { site =>
      dipConnector.getApiVersion(site)
        .recover { case t => t.getMessage.asLeft[String] }
        .map {
          case Right(v) =>
            availabilityBuffer.add(ResponsivityReport(site, Responsivity.success, Instant.now(clock), Some(v)))
            Option.when(isSiteApiVersionSupported(v))(site).asRight
          case Left(err) =>
            log.debug(s"Site $site unreachable: $err")
            availabilityBuffer.add(ResponsivityReport(site, Responsivity.failure, Instant.now(clock)))
            site.asLeft
        }
    }.map { results =>
      val unreachable = results.collect { case Left(site) => site }
      if (unreachable.nonEmpty)
        log.warn(s"Skipping ${unreachable.size} unreachable DIP site(s): " +
          unreachable.map(_.value).sorted.mkString(", "))
      results.collect { case Right(Some(site)) => site }
    }
  }

  /**
   * Communicates with all the configured DIP nodes, queries them for
   * new  [[Report]]s, i.e. with status [[Status.Unsubmitted]], and stores
   * them in the [[pollingQueue]]
   */
  private[core] def pollReports(validSites: Seq[Code[Site]],
                                availabilityBuffer:ConcurrentLinkedQueue[ResponsivityReport])
  : Future[Any] = {
    log.info(s"Polling Reports from ${config.sites.size} sites with up " +
      s"to ${config.activeUseCases.size} usecases")
    config.sites.toList
      .filter(configVal => validSites.contains(configVal._1))
      .sortBy(_._1.value) // Just for easier log reading: sort the sites alphabetically
      .traverse {
        case (site,info) =>
          info.useCases.intersect(config.activeUseCases) // ensure only active use cases are polled
            .toList
            .traverse { useCase =>

              log.debug(s"Polling $useCase SubmissionReports of $site")
              dipConnector.submissionReports(
                site,
                useCase,
                Filter(
                  status = Some(Set(Status.Unsubmitted:Status.Value))
                )
              )
              .andThen {
                case Success(Right(reports)) =>
                  log.debug(s"Enqueuing ${reports.size} $useCase SubmissionReports")
                  pollingQueue.saveIfAbsent(reports)

                case Success(Left(err)) =>
                  log.warn(s"Problem polling $useCase SubmissionReports of " +
                    s"site $site: $err")
                  availabilityBuffer.add(ResponsivityReport(site, Responsivity.failure, Instant.now(clock)))
              }
              // Recover lest the Future traversal be "short-circuited" into a failed Future
              .recover {
                case t =>
                  log.warn(s"Error(s) occurred polling $useCase " +
                    s"SubmissionReports of $site", t)
                  availabilityBuffer.add(ResponsivityReport(site, Responsivity.failure, Instant.now(clock)))
                  t.getMessage.asLeft
              }
          }
      }
  }


  /**
   * Communicates with the BfArM, sends them [[BfarmReport]] entities, each based
   * on one of all the [[Report]] entities in the [[pollingQueue]]
   * that are ready for submission, i.e. in status [[Status.ReportBackedup]], or
   * in status [[Status.Unsubmitted]] if no backup is required (no MVH consent).
   * After this upload their status is changed to [[Status.SubmittedToBfarm]]
   *
   * Uploads are made sequentially. Once BfArM is unavailable ([[BfarmUnavailableException]]),
   * the remaining reports keep their status and are uploaded in a later cycle.
   *
   * @param reports the reports still to upload in this cycle, all ready ones by default
   */
  private[core] def uploadReportsToBfarm(
    reports: List[Report] =
      pollingQueue.entries(
        report => report.status == Status.ReportBackedup ||
          (report.status == Status.Unsubmitted && !report.hasMvhConsent)
      ).toList
  ): Future[Unit] =
    reports match {
      case Nil => Future.unit
      case report :: rest =>
        bfarmConnector.upload(BfarmReport(report)).transformWith {
          case Success(Right(_)) =>
            log.info(s"SubmissionReport Uploaded: Site ${report.site.code}, TAN ${report.id}")
            pollingQueue.replace(report.copy(status = Status.SubmittedToBfarm))
            uploadReportsToBfarm(rest)

          case Success(Left(msg)) =>
            log.error(s"Problem uploading SubmissionReport: Site ${report.site.code}, TAN ${report.id} - $msg")
            uploadReportsToBfarm(rest)

          case Failure(t: BfarmUnavailableException) =>
            log.error(s"${t.getMessage} - deferring the upload of ${reports.size} SubmissionReports to the next cycle")
            Future.unit

          case Failure(t) =>
            log.error(s"Problem uploading SubmissionReport: Site ${report.site.code}, TAN ${report.id} - ${t.getMessage}")
            uploadReportsToBfarm(rest)
        }
    }

  /**
   * Limits the number of submissions that can be processed simultaneously
   * in [[confirmReportsToSource]], which is additionally limited by the actual
   * number of available threads
   */
  private[core] val nSimultaneousSubmissionConfirmations:Int = 50
  private[core] val nSimultaneousSubmissionDownloads:Int = 4

  /**
   * Send "submission confirmations" to the DIP nodes for each SubmissionReport
   * that has been successfully submitted to BfArM. If successful the
   * SubmissionReport is elevated to status [[Status.ConfirmedToSource]]
   *
   * NOTE: Given that some DIP nodes are placed behind an Apache Tomcat server,
   * which only handles up to 200 sockets simultaneously by default, explicit
   * batching is applied to avoid deadlock in case more than 200
   * SubmissionReports were processed in parallel here.
   *
   * Only reports of `validSites` are confirmed, so that sites which failed the
   * availability check in [[getApiCompatibleDipSites]] are not flooded with requests.
   * The other reports remain in status [[Status.SubmittedToBfarm]] and are
   * confirmed in a later cycle.
   */
  private[core] def confirmReportsToSource(validSites: Seq[Code[Site]],
                                           availabilityBuffer:ConcurrentLinkedQueue[ResponsivityReport])
  :Future[Seq[Either[String,Report]]] =
    batchTraverse[Report, Seq, Future, Either[String, Report]](
      pollingQueue.entries(_.status == Status.SubmittedToBfarm)
        .filter(report => validSites.contains(report.site.code)),
      nSimultaneousSubmissionConfirmations
    )(
      report => dipConnector.confirmSubmitted(report)
        // Recover lest the Future traversal be "short-circuited" into a failed Future
        .recover { case t => t.getMessage.asLeft[Report] }
        .map {
          case Right(_) =>
            val asConfirmed = report.copy(status = Status.ConfirmedToSource)
            pollingQueue.replace(asConfirmed) match {
              case Right(_) =>
                log.debug(s"Submission confirmed: Site ${report.site.code}, TAN ${report.id}")
                asConfirmed.asRight
              case Left(err) =>
                log.error(s"Problem storing confirmed status: Site ${report.site.code}, TAN ${report.id} - $err")
                err.asLeft
            }

          case Left(msg) =>
            log.warn(s"Problem confirming submission: Site ${report.site.code}, TAN ${report.id} - $msg")
            availabilityBuffer.add(ResponsivityReport(report.site.code, Responsivity.failure, Instant.now(clock)))
            msg.asLeft
        }
    )

  /**
   * Downloads, encrypts and stores the submissions of the reports (with MVH consent)
   * in status [[Status.Unsubmitted]], before they are submitted to BfArM. If successful,
   * the report is elevated to status [[Status.SubmissionBackedup]], otherwise it
   * remains unsubmitted and is retried in the next cycle.
   */
  def backupSubmissions(validSites: Seq[Code[Site]],
                        availabilityBuffer:ConcurrentLinkedQueue[ResponsivityReport],
                        persistence: LongTermStore = longTermStore):Future[Any] = {
    batchTraverse[Report, Seq, Future, Either[String, Report]](
      pollingQueue.entries(report => report.status == Status.Unsubmitted)
        .filter(report => validSites.contains(report.site.code))
        .filter(report => report.hasMvhConsent),
      nSimultaneousSubmissionDownloads
    )(
      report => dipConnector.downloadSubmission(report).map {
        case Right(submission) =>
          persistence.backupSubmission(report,encryptor.encrypt(submission)) match {
            case Right(_) =>
              //backup saved successful
              val asBackedUp = report.copy(status = Status.SubmissionBackedup)
              pollingQueue.replace(asBackedUp).map(_ => asBackedUp)

            case Left(storeError) =>
              val msg = s"Problem storing submission for backup: Site ${report.site.code}, " +
                s"TAN ${report.id} - $storeError"
              log.error(msg)
              msg.asLeft[Report]
          }

        case Left(downloadError) =>
          availabilityBuffer.add(ResponsivityReport(report.site.code, Responsivity.failure, Instant.now(clock)))
          val msg = s"Problem downloading submission for backup: Site ${report.site.code}, " +
            s"TAN ${report.id} - $downloadError"
          log.warn(msg)
          msg.asLeft[Report]
      }
    )
  }

  /**
   * Stores the reports (with MVH consent) after their submission was stored
   * @return
   */
  def backupReports(persistence: LongTermStore = longTermStore):Seq[Either[String,Report]] = {
    pollingQueue.entries(_.status == Status.SubmissionBackedup).map(

      report => persistence.backupReport(report,encryptor.encrypt(Json.toJson(report))) match {
        case Right(_) =>
          //backup saved successful
          val asBackedUp: Report = report.copy(status = Status.ReportBackedup)
          pollingQueue.replace(asBackedUp).map(_ => asBackedUp:Report)

        case Left(storeError) =>
          val msg = s"Problem storing report for backup: Site ${report.site.code}, " +
            s"TAN ${report.id} - $storeError"
          log.error(msg)
          msg.asLeft[Report]
      }

    )
  }

  /**
   * Checks the queue for submissions in the final state [[Status.ConfirmedToSource]],
   * stores them for the quarter report via [[LongTermStore.backupForQuarterReport]]
   * and removes them from the queue.
   * If storing fails, the report stays in the queue and is retried in the next cycle.
   */
  def flushReportQueue(persistence: LongTermStore = longTermStore):Unit = {

    pollingQueue.entries(_.status == Status.ConfirmedToSource)
      .foreach(report =>
        persistence.backupForQuarterReport(report) match {
          case Right(_) => pollingQueue.removeFromQueue(report)
          case Left(storeError) =>
            log.error(s"Problem storing report for quarter report: Site ${report.site.code}, " +
              s"TAN ${report.id} - $storeError")
        }
    )
  }

  /**
   * First api-gateway version exposing the deletion-events endpoint (major, minor, patch)
   */
  private val deletionEndpointMinVersion = (1, 3, 2)
  private val fullVersionPattern = raw"(\d+)\.(\d+)\.(\d+).*".r

  private[core] def supportsDeletionEndpoint(version: String): Boolean =
    version match {
      case fullVersionPattern(major, minor, patch) =>
        Ordering[(Int,Int,Int)].gteq((major.toInt, minor.toInt, patch.toInt), deletionEndpointMinVersion)
      case _ => false
    }

  /**
   * Iterates over those `validSites` whose API version, as recorded in `availabilityBuffer` by
   * [[getApiCompatibleDipSites]], supports the deletion-events endpoint (see [[supportsDeletionEndpoint]]),
   * and their active UseCases. The other sites are skipped, which is logged once at info level.
   * For each, fetches every
   * [[DeletionEvent]] that occurred since each was last queried, via [[deletionEventService]],
   * and applies each of them to the backups via [[LongTermStore.applyDeletion]].
   * A site's last-queried timestamp is only advanced if all of its events were applied successfully.
   *
   * @return all successfully applied DeletionEvents
   */
  def syncDeletions(validSites: Seq[Code[Site]],
                    availabilityBuffer:ConcurrentLinkedQueue[ResponsivityReport],
                    persistence: LongTermStore = longTermStore):Future[Seq[DeletionEvent]] = {
    val versions =
      availabilityBuffer.asScala
        .collect { case ResponsivityReport(site, _, _, Some(version)) => site -> version }
        .toMap
    val (compatibleSites, outdatedSites) =
      validSites.partition(site => versions.get(site).exists(supportsDeletionEndpoint))
    if (outdatedSites.nonEmpty)
      log.info(
        s"Not querying DeletionEvents of ${outdatedSites.size} site(s) not yet updated to expose the deletion endpoint " +
        s"(version >= ${deletionEndpointMinVersion.productIterator.mkString(".")}): " +
        outdatedSites.map(site => s"$site (${versions.getOrElse(site, "unknown version")})").mkString(", ")
      )
    Future.traverse(
      for {
        site    <- compatibleSites
        useCase <- config.sites.get(site)
                     .map(_.useCases.intersect(config.activeUseCases).toSeq)
                     .getOrElse(Seq.empty)
      } yield site -> useCase
    ){
      case (site,useCase) =>
        deletionEventService.deletionEvents(site,useCase) { event =>
          persistence.applyDeletion(Coding[Site](site.value),useCase,event,encryptor.encrypt(Json.toJson(event)))
            .left.map { err =>
              log.error(s"Failed to apply DeletionEvent ${event.tan.value} of site $site: $err")
              err
            }
        }
          .andThen {
            case Success(Left(err)) =>
              log.warn(s"Problem polling $useCase DeletionEvents of site $site: $err")
              availabilityBuffer.add(ResponsivityReport(site, Responsivity.failure, Instant.now(clock)))
          }
          .recover {
            case t =>
              log.warn(s"Error(s) occurred polling $useCase DeletionEvents of site $site", t)
              availabilityBuffer.add(ResponsivityReport(site, Responsivity.failure, Instant.now(clock)))
              t.getMessage.asLeft
          }
    }
    .map(_.collect { case Right(events) => events }.flatten)
  }
}
