/*
 * Copyright 2024 HM Revenue & Customs
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package connectors

import audit._
import com.google.inject.Inject
import config.AppConfig
import models.{AFTOverview, AFTVersion}
import play.api.Logger
import play.api.http.Status
import play.api.http.Status._
import play.api.libs.json._
import play.api.libs.ws.JsonBodyWritables.writeableOf_JsValue
import play.api.mvc.RequestHeader
import services.AFTService
import uk.gov.hmrc.http._
import uk.gov.hmrc.http.client.HttpClientV2
import utils.HttpResponseHelper

import java.net.URL
import java.time.Instant
import scala.concurrent.{ExecutionContext, Future}

final class ReturnAlreadySubmittedException extends HttpException("AFT return already submitted", UNPROCESSABLE_ENTITY)

class AFTConnector @Inject()(
                              httpClient2: HttpClientV2,
                              config: AppConfig,
                              auditService: AuditService,
                              fileAFTReturnAuditService: FileAFTReturnAuditService,
                              aftVersionsAuditEventService: GetAFTVersionsAuditService,
                              aftDetailsAuditEventService: GetAFTDetailsAuditService,
                              aftService: AFTService,
                              headerUtils: HeaderUtils
                            )
  extends HttpErrorFunctions
    with HttpResponseHelper {

  private val logger = Logger(classOf[AFTConnector])
  private val alreadySubmittedCodes = Set("004", "161")
  private val filingResponse = Reads[JsObject] { json =>
    for {
      success <- (json \ "success").validate[JsObject]
      _ <- (success \ "processingDate").validate[Instant]
    } yield success
  }

  def fileAFTReturn(pstr: String, journeyType: String, data: JsValue)
                   (implicit headerCarrier: HeaderCarrier, ec: ExecutionContext, request: RequestHeader): Future[HttpResponse] = {
    val fileUrl = url"${config.fileAFTReturnURL}/$pstr"
    val zeroedOut = aftService.isChargeZeroedOut(data)
    val result = httpClient2.post(fileUrl)
      .withBody(data)
      .setHeader(headerUtils.hipHeaders *)
      .transform(_.withRequestTimeout(config.hipTimeout))
      .execute[HttpResponse].map { response =>
        response.status match {
          case CREATED =>
            val success = response.json.as(filingResponse)
            HttpResponse(CREATED, Json.stringify(success))
          case UNPROCESSABLE_ENTITY if hipErrorCode(response, "error").exists(alreadySubmittedCodes) =>
            throw new ReturnAlreadySubmittedException
          case _ => handleErrorResponse("POST", fileUrl.toString, journeyType)(response)
        }
      } andThen fileAFTReturnAuditService.sendFileAFTReturnAuditEvent(pstr, journeyType, data)

    if (zeroedOut) result.andThen(fileAFTReturnAuditService.sendFileAFTReturnWhereOnlyOneChargeWithNoValueAuditEvent(pstr, journeyType, data))
    else result
  }

  //scalastyle:off cyclomatic.complexity
  def getAftOverview(pstr: String, startDate: String, endDate: String)
                    (implicit headerCarrier: HeaderCarrier, ec: ExecutionContext): Future[Seq[AFTOverview]] = {

    val getAftVersionUrl = url"${config.getAftOverviewUrl.format(pstr, startDate, endDate)}"

    logger.debug("Get overview (IF) called - URL:" + getAftVersionUrl)

    httpClient2.get(getAftVersionUrl).setHeader(headerUtils.integrationFrameworkHeader *).execute[HttpResponse].map { response =>
      response.status match {
        case OK =>
          Json.parse(response.body).validate[Seq[AFTOverview]](Reads.seq(AFTOverview.rds)) match {
            case JsSuccess(versions, _) => versions
            case JsError(errors) => throw JsResultException(errors)
          }
        case NOT_FOUND =>
          val singleError = (Json.parse(response.body) \ "code").asOpt[String]
          val multipleError = (Json.parse(response.body) \ "failures").asOpt[JsArray]
          (singleError, multipleError) match {
            case (Some(err), _) if err.equals("NO_REPORT_FOUND") =>
              logger.info("The remote endpoint has indicated No Scheme report was found for the given period.")
              Seq.empty[AFTOverview]
            case (_, Some(seqErr)) =>
              val isAnyNoReportFound = seqErr.value.exists(jsValue => (jsValue \ "code").asOpt[String].contains("NO_REPORT_FOUND"))
              if (isAnyNoReportFound) {
                logger.info("The remote endpoint has indicated No Scheme report was found for the given period.")
                Seq.empty[AFTOverview]
              } else {
                handleErrorResponse("GET", getAftVersionUrl.toString)(response)
              }
            case _ => handleErrorResponse("GET", getAftVersionUrl.toString)(response)
          }
        case _ =>
          handleErrorResponse("GET", getAftVersionUrl.toString)(response)
      }
    }
  }

  private def fetchAftDetails(detailsUrl: URL)(implicit hc: HeaderCarrier, ec: ExecutionContext): Future[JsValue] =
    httpClient2.get(detailsUrl)
      .setHeader(headerUtils.hipHeaders *)
      .transform(_.withRequestTimeout(config.hipTimeout))
      .execute[HttpResponse].map { response =>
        response.status match {
          case OK => (response.json \ "success").as[JsObject]
          case UNPROCESSABLE_ENTITY if hipErrorCode(response, "error").contains("103") =>
            throw new NotFoundException("AFT return not found")
          case _ => handleErrorResponse("GET", detailsUrl.toString)(response)
        }
      }

  def getAftDetails(pstr: String, startDate: String, aftVersion: String)
                   (implicit headerCarrier: HeaderCarrier, ec: ExecutionContext, request: RequestHeader): Future[JsValue] = {

    val detailsUrl = url"${config.getAftDetailsUrl}/$pstr?quarterStartDate=$startDate&aftVersion=$aftVersion"
    fetchAftDetails(detailsUrl).andThen(aftDetailsAuditEventService.sendAFTDetailsAuditEvent(pstr, startDate))
  }

  def getAftDetails(pstr: String, fbNumber: String)
                   (implicit headerCarrier: HeaderCarrier, ec: ExecutionContext, request: RequestHeader): Future[Option[JsValue]] = {

    val detailsUrl = url"${config.getAftDetailsUrl}/$pstr?fbNumber=$fbNumber"
    fetchAftDetails(detailsUrl).map(Some(_)).recover {
      case _: NotFoundException => None
    } andThen aftDetailsAuditEventService.sendOptionAFTDetailsAuditEvent(pstr, fbNumber)
  }

  def getAftVersions(pstr: String, startDate: String)
                    (implicit headerCarrier: HeaderCarrier, ec: ExecutionContext, request: RequestHeader): Future[Seq[AFTVersion]] = {

    val getAftVersionUrl = url"${config.getAftVersionUrl.format(pstr, startDate)}"

    logger.warn(s"getAftVersions from (IF) started")
    val res = httpClient2.get(getAftVersionUrl).setHeader(headerUtils.integrationFrameworkHeader *).execute[HttpResponse].map {
      response =>
        response.status match {
          case OK =>
            auditService.sendEvent(GetAFTVersions(pstr, startDate, Status.OK, Some(Json.parse(response.body))))

            Json.parse(response.body).validate[Seq[AFTVersion]](Reads.seq(AFTVersion.rds)) match {
              case JsSuccess(versions, _) => versions
              case JsError(errors) => throw JsResultException(errors)
            }
          case _ =>
            handleErrorResponse("GET", getAftVersionUrl.toString)(response)
        }
    } andThen aftVersionsAuditEventService.sendAFTVersionsAuditEvent(pstr, startDate)
    logger.warn(s"getAftVersions from (IF) finished")
    res
  }
}
