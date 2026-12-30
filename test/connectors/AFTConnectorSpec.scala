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
import com.github.tomakehurst.wiremock.client.WireMock._
import models.enumeration.JourneyType
import models.{AFTOverview, AFTOverviewVersion}
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.{times, verify, when}
import org.mockito.{ArgumentCaptor, Mockito}
import org.scalatest.matchers.must.Matchers
import org.scalatest.wordspec.AsyncWordSpec
import org.scalatestplus.mockito.MockitoSugar
import play.api.http.Status
import play.api.http.Status._
import play.api.inject.bind
import play.api.inject.guice.GuiceableModule
import play.api.libs.json.{JsResultException, Json}
import play.api.mvc.RequestHeader
import play.api.test.FakeRequest
import repository._
import services.AFTService
import uk.gov.hmrc.http._
import utils.{JsonFileReader, WireMockHelper}

import java.time.LocalDate

class AFTConnectorSpec extends AsyncWordSpec with Matchers with WireMockHelper with JsonFileReader with MockitoSugar { // scalastyle:off magic.number

  private implicit lazy val hc: HeaderCarrier = HeaderCarrier(authorization = Some(Authorization("Bearer inbound")))
  private implicit lazy val rh: RequestHeader = FakeRequest("", "")

  override protected def portConfigKey: String = "microservice.services.hip.port"
  override protected def additionalConfig: Map[String, Any] =
    Map("microservice.services.if-hod.port" -> server.port())

  private val mockAuditService = mock[AuditService]
  private val mockAftService = mock[AFTService]

  private lazy val connector: AFTConnector = injector.instanceOf[AFTConnector]

  override protected def bindings: Seq[GuiceableModule] =
    Seq(
      bind[AuditService].toInstance(mockAuditService),
      bind[AFTService].toInstance(mockAftService),
      bind[AftBatchedDataCacheRepository].toInstance(mock[AftBatchedDataCacheRepository]),
      bind[AftOverviewCacheRepository].toInstance(mock[AftOverviewCacheRepository]),
      bind[FileUploadReferenceCacheRepository].toInstance(mock[FileUploadReferenceCacheRepository]),
      bind[FileUploadOutcomeRepository].toInstance(mock[FileUploadOutcomeRepository]),
      bind[FinancialInfoCacheRepository].toInstance(mock[FinancialInfoCacheRepository]),
      bind[FinancialInfoCreditAccessRepository].toInstance(mock[FinancialInfoCreditAccessRepository])
    )

  private val pstr = "test-pstr"
  private val startDt = "2020-01-01"
  private val endDate = "2021-06-30"
  private val aftSubmitUrl = s"/RESTAdapter/pension-online/aft/return/$pstr"
  private val getAftDetailsUrl = s"/RESTAdapter/pension-online/aft/details/$pstr"
  private val byQuarterUrl = s"$getAftDetailsUrl?quarterStartDate=$startDt&aftVersion=001"
  private val fbNumber = "123456789012"
  private val byFormBundleUrl = s"$getAftDetailsUrl?fbNumber=$fbNumber"

  private val getAftOverviewUrl = s"/pension-online/reports/overview/pods/$pstr/AFT?fromDate=$startDt&toDate=$endDate"
  private val overview1 = AFTOverview(LocalDate.of(2020, 4, 1), LocalDate.of(2020, 6, 30),
    tpssReportPresent = false,
    Some(AFTOverviewVersion(3, submittedVersionAvailable = false, compiledVersionAvailable = true)))
  private val overview2 = AFTOverview(LocalDate.of(2020, 7, 1), LocalDate.of(2020, 10, 31),
    tpssReportPresent = false,
    Some(AFTOverviewVersion(2, submittedVersionAvailable = true, compiledVersionAvailable = true)))
  private val aftOverview = Seq(overview1, overview2)
  private val journeyType = JourneyType.AFT_SUBMIT_RETURN.toString

  private def businessError(code: String) = aResponse().withStatus(UNPROCESSABLE_ENTITY).withBody(
    Json.obj("error" -> Json.obj("processingDate" -> "2026-01-01T00:00:00Z", "code" -> code, "text" -> "Business error")).toString()
  )

  "get aft details" must {

    val details = Json.obj(
      "aftDetails" -> Json.obj("aftStatus" -> "Submitted", "aftVersion" -> "001", "quarterStartDate" -> startDt),
      "schemeDetails" -> Json.obj("pstr" -> pstr),
      "chargeDetails" -> Json.obj()
    )
    val hipResponse = Json.obj("success" -> details)

    "return the details inside success when looking up a quarter and version" in {
      server.stubFor(
        get(urlEqualTo(byQuarterUrl))
          .withHeader("Authorization", equalTo("Basic bG9jYWw6bG9jYWw="))
          .withHeader("quarterStartDate", absent())
          .withHeader("aftVersion", absent())
          .willReturn(okJson(hipResponse.toString()))
      )

      connector.getAftDetails(pstr, startDt, "001").map(_ mustBe details)
    }

    "return the details inside success when looking up a form bundle number" in {
      server.stubFor(
        get(urlEqualTo(byFormBundleUrl))
          .withHeader("fbNumber", absent())
          .willReturn(okJson(hipResponse.toString()))
      )

      connector.getAftDetails(pstr, fbNumber).map(_ mustBe Some(details))
    }

    "reject a 200 response missing the success wrapper" in {
      server.stubFor(get(urlEqualTo(byQuarterUrl)).willReturn(okJson(details.toString())))

      recoverToSucceededIf[JsResultException](connector.getAftDetails(pstr, startDt, "001"))
    }

    "reject a non-object success value on a form bundle lookup" in {
      server.stubFor(get(urlEqualTo(byFormBundleUrl)).willReturn(okJson("""{"success":[]}""")))

      recoverToSucceededIf[JsResultException](connector.getAftDetails(pstr, fbNumber))
    }

    "report a missing return for code 103 on a quarter lookup" in {
      server.stubFor(get(urlEqualTo(byQuarterUrl)).willReturn(businessError("103")))
      recoverToSucceededIf[NotFoundException](connector.getAftDetails(pstr, startDt, "001"))
    }

    "return None for code 103 on a form bundle lookup" in {
      server.stubFor(get(urlEqualTo(byFormBundleUrl)).willReturn(businessError("103")))
      connector.getAftDetails(pstr, fbNumber).map(_ mustBe None)
    }

    "propagate forbidden access on a form bundle lookup" in {
      server.stubFor(get(urlEqualTo(byFormBundleUrl)).willReturn(forbidden()))
      recoverToExceptionIf[UpstreamErrorResponse](connector.getAftDetails(pstr, fbNumber)).map {
        _.statusCode mustBe FORBIDDEN
      }
    }

    "propagate other business errors on a form bundle lookup" in {
      server.stubFor(get(urlEqualTo(byFormBundleUrl)).willReturn(businessError("049")))
      recoverToExceptionIf[UpstreamErrorResponse](connector.getAftDetails(pstr, fbNumber)).map {
        _.statusCode mustBe UNPROCESSABLE_ENTITY
      }
    }
  }

  "fileAFTReturn" must {

    val successResponse = Json.obj("processingDate" -> "2026-01-01T00:00:00Z", "formBundleNumber" -> fbNumber)
    val hipResponse = Json.obj("success" -> successResponse)

    "send the HIP headers and return the unwrapped 201 response" in {
      val data = Json.obj(fields = "Id" -> "value")
      server.stubFor(
        post(urlEqualTo(aftSubmitUrl))
          .withHeader("Authorization", equalTo("Basic bG9jYWw6bG9jYWw="))
          .withHeader("Content-Type", containing("application/json"))
          .withHeader("correlationid", matching("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}"))
          .withHeader("X-Originating-System", equalTo("MDTP"))
          .withHeader("X-Transmitting-System", equalTo("HIP"))
          .withHeader("X-Receipt-Date", matching("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z"))
          .withHeader("Environment", absent())
          .withRequestBody(equalTo(Json.stringify(data)))
          .willReturn(aResponse().withStatus(CREATED).withBody(hipResponse.toString()))
      )
      when(mockAftService.isChargeZeroedOut(any())).thenReturn(false)

      connector.fileAFTReturn(pstr, journeyType, data) map { response =>
        response.status mustBe CREATED
        response.json mustBe successResponse
      }
    }

    "reject a 201 without a success object" in {
      server.stubFor(post(urlEqualTo(aftSubmitUrl)).willReturn(aResponse().withStatus(CREATED).withBody("{}")))
      recoverToSucceededIf[JsResultException](connector.fileAFTReturn(pstr, journeyType, Json.obj()))
    }

    "reject a 201 missing the processing date" in {
      server.stubFor(post(urlEqualTo(aftSubmitUrl)).willReturn(aResponse().withStatus(CREATED).withBody("""{"success":{}}""")))
      recoverToSucceededIf[JsResultException](connector.fileAFTReturn(pstr, journeyType, Json.obj()))
    }

    "accept a processing date without the optional form bundle number" in {
      val processingDateOnly = successResponse - "formBundleNumber"
      val body = Json.obj("success" -> processingDateOnly)
      server.stubFor(post(urlEqualTo(aftSubmitUrl)).willReturn(aResponse().withStatus(CREATED).withBody(body.toString())))
      connector.fileAFTReturn(pstr, journeyType, Json.obj()).map(_.json mustBe processingDateOnly)
    }

    Seq("004", "161").foreach { code =>
      s"identify an already submitted return for HIP code $code" in {
        server.stubFor(post(urlEqualTo(aftSubmitUrl)).willReturn(businessError(code)))
        Mockito.reset(mockAuditService)
        val data = Json.obj()
        recoverToExceptionIf[ReturnAlreadySubmittedException](connector.fileAFTReturn(pstr, journeyType, data)).map { _ =>
          val eventCaptor = ArgumentCaptor.forClass(classOf[FileAftReturn])
          verify(mockAuditService).sendEvent(eventCaptor.capture())(any(), any())
          eventCaptor.getValue mustBe FileAftReturn(pstr, journeyType, UNPROCESSABLE_ENTITY, data, None)
        }
      }
    }

    "propagate form bundle failure 003 as an error" in {
      server.stubFor(post(urlEqualTo(aftSubmitUrl)).willReturn(businessError("003")))
      recoverToExceptionIf[UpstreamErrorResponse](connector.fileAFTReturn(pstr, journeyType, Json.obj())).map {
        _.statusCode mustBe UNPROCESSABLE_ENTITY
      }
    }

    "audit the 201 status and unwrapped AFT response" in {
      Mockito.reset(mockAuditService)
      val data = Json.obj(fields = "Id" -> "value")
      server.stubFor(
        post(urlEqualTo(aftSubmitUrl))
          .withRequestBody(equalTo(Json.stringify(data)))
          .willReturn(
            aResponse().withStatus(CREATED).withBody(hipResponse.toString())
          )
      )
      when(mockAftService.isChargeZeroedOut(any())).thenReturn(false)
      val eventCaptor = ArgumentCaptor.forClass(classOf[FileAftReturn])
      connector.fileAFTReturn(pstr, journeyType, data).map { _ =>
        verify(mockAuditService, times(1)).sendEvent(eventCaptor.capture())(any(), any())
        eventCaptor.getValue mustEqual FileAftReturn(pstr, journeyType, Status.CREATED, data, Some(successResponse))
      }
    }

    "audit the 201 status and unwrapped response for one charge with no value" in {
      Mockito.reset(mockAuditService)
      val data = Json.obj(fields = "Id" -> "value")
      server.stubFor(
        post(urlEqualTo(aftSubmitUrl))
          .withRequestBody(equalTo(Json.stringify(data)))
          .willReturn(
            aResponse().withStatus(CREATED).withBody(hipResponse.toString())
          )
      )
      when(mockAftService.isChargeZeroedOut(any())).thenReturn(true)
      val eventCaptor = ArgumentCaptor.forClass(classOf[AuditEvent])
      connector.fileAFTReturn(pstr, journeyType, data).map { _ =>
        verify(mockAuditService, times(2)).sendEvent(eventCaptor.capture())(any(), any())
        eventCaptor.getValue mustEqual FileAFTReturnOneChargeAndNoValue(pstr, journeyType, Status.CREATED, data, Some(successResponse))
      }
    }

    "return BAD REQUEST when ETMP has returned BadRequestException" in {
      val data = Json.obj(fields = "Id" -> "value")
      server.stubFor(
        post(urlEqualTo(aftSubmitUrl))
          .withRequestBody(equalTo(Json.stringify(data)))
          .willReturn(
            badRequest()
          )
      )
      when(mockAftService.isChargeZeroedOut(any())).thenReturn(false)
      recoverToExceptionIf[BadRequestException] {
        connector.fileAFTReturn(pstr, journeyType, data)
      } map {
        _.responseCode mustEqual BAD_REQUEST
      }
    }

    "return NOT FOUND when ETMP has returned NotFoundException" in {
      val data = Json.obj(fields = "Id" -> "value")
      server.stubFor(
        post(urlEqualTo(aftSubmitUrl))
          .withRequestBody(equalTo(Json.stringify(data)))
          .willReturn(
            notFound()
          )
      )

      recoverToExceptionIf[NotFoundException] {
        connector.fileAFTReturn(pstr, journeyType, data)
      } map {
        _.responseCode mustEqual NOT_FOUND
      }
    }

    "send the FileAftReturn audit event when ETMP has returned NotFoundException" in {
      Mockito.reset(mockAuditService)
      val data = Json.obj(fields = "Id" -> "value")
      server.stubFor(
        post(urlEqualTo(aftSubmitUrl))
          .withRequestBody(equalTo(Json.stringify(data)))
          .willReturn(
            notFound()
          )
      )
      val eventCaptor = ArgumentCaptor.forClass(classOf[FileAftReturn])

      recoverToExceptionIf[NotFoundException] {
        connector.fileAFTReturn(pstr, journeyType, data)
      } map { _ =>
        verify(mockAuditService, times(1)).sendEvent(eventCaptor.capture())(any(), any())
        eventCaptor.getValue mustEqual FileAftReturn(pstr, journeyType, Status.NOT_FOUND, data, None)
      }
    }

    "return Upstream5xxResponse when ETMP has returned Internal Server Error" in {
      val data = Json.obj(fields = "Id" -> "value")
      server.stubFor(
        post(urlEqualTo(aftSubmitUrl))
          .withRequestBody(equalTo(Json.stringify(data)))
          .willReturn(
            serverError()
          )
      )
      recoverToExceptionIf[UpstreamErrorResponse](connector.fileAFTReturn(pstr, journeyType, data)) map {
        _.statusCode `mustBe` INTERNAL_SERVER_ERROR
      }
    }

    "send the FileAftReturn audit event when ETMP has returned Internal Server Error" in {
      Mockito.reset(mockAuditService)
      val data = Json.obj(fields = "Id" -> "value")
      server.stubFor(
        post(urlEqualTo(aftSubmitUrl))
          .withRequestBody(equalTo(Json.stringify(data)))
          .willReturn(
            serverError()
          )
      )
      when(mockAftService.isChargeZeroedOut(any())).thenReturn(false)
      val eventCaptor = ArgumentCaptor.forClass(classOf[FileAftReturn])
      recoverToExceptionIf[UpstreamErrorResponse](connector.fileAFTReturn(pstr, journeyType, data)) map { _ =>
        verify(mockAuditService, times(1)).sendEvent(eventCaptor.capture())(any(), any())
        eventCaptor.getValue mustEqual FileAftReturn(pstr, journeyType, Status.INTERNAL_SERVER_ERROR, data, None)
      }
    }
  }


  "getAftOverview" must {
    "return the seq of overviewDetails returned from the ETMP" in {
      val aftOverviewResponseJson = Json.arr(
        Json.obj(
          "periodStartDate" -> "2020-04-01",
          "periodEndDate" -> "2020-06-30",
          "numberOfVersions" -> 3,
          "submittedVersionAvailable" -> "No",
          "compiledVersionAvailable" -> "Yes"
        ),
        Json.obj(
          "periodStartDate" -> "2020-07-01",
          "periodEndDate" -> "2020-10-31",
          "numberOfVersions" -> 2,
          "submittedVersionAvailable" -> "Yes",
          "compiledVersionAvailable" -> "Yes"
        )
      )

      server.stubFor(
        get(urlEqualTo(getAftOverviewUrl))
          .willReturn(
            ok
              .withHeader("Content-Type", "application/json")
              .withBody(aftOverviewResponseJson.toString())
          )
      )
      connector.getAftOverview(pstr, startDt, endDate).map { response =>
        response.mustBe(aftOverview)
      }
    }

    "return a BadRequestException for BAD REQUEST - 400" in {
      server.stubFor(
        get(urlEqualTo(getAftOverviewUrl))
          .willReturn(
            badRequest
              .withHeader("Content-Type", "application/json")
              .withBody(errorResponse("INVALID_PSTR"))
          )
      )

      recoverToExceptionIf[BadRequestException] {
        connector.getAftOverview(pstr, startDt, endDate)
      } map { errorResponse =>
        errorResponse.responseCode mustEqual BAD_REQUEST
        errorResponse.message must include("INVALID_PSTR")
      }
    }

    "return a Seq.empty for NOT FOUND - 404 with response code NO_REPORT_FOUND" in {
      server.stubFor(
        get(urlEqualTo(getAftOverviewUrl))
          .willReturn(
            notFound
              .withBody(errorResponse("NO_REPORT_FOUND"))
          )
      )

      connector.getAftOverview(pstr, startDt, endDate) map { response =>
        response.mustEqual(Seq.empty)
      }
    }

    "return a Seq.empty for 404 with response code NO_REPORT_FOUND in a sequence of errors" in {
      server.stubFor(
        get(urlEqualTo(getAftOverviewUrl))
          .willReturn(
            notFound
              .withBody(seqErrorResponse("NO_REPORT_FOUND"))
          )
      )

      connector.getAftOverview(pstr, startDt, endDate) map { response =>
        response.mustEqual(Seq.empty)
      }
    }

    "return a NotFoundException for a 404 response code without NO_REPORT_FOUND in a sequence of errors" in {
      server.stubFor(
        get(urlEqualTo(getAftOverviewUrl))
          .willReturn(
            notFound
              .withBody(seqErrorResponse("SOME_OTHER_ERROR"))
          )
      )

      recoverToExceptionIf[NotFoundException] {
        connector.getAftOverview(pstr, startDt, endDate)
      } map { response =>
        response.responseCode mustEqual NOT_FOUND
        response.message must include("SOME_OTHER_ERROR")
      }
    }

    "return a NotFoundException for NOT FOUND - 404" in {
      server.stubFor(
        get(urlEqualTo(getAftOverviewUrl))
          .willReturn(
            notFound
              .withBody(errorResponse("NOT_FOUND"))
          )
      )

      recoverToExceptionIf[NotFoundException] {
        connector.getAftOverview(pstr, startDt, endDate)
      } map { response =>
        response.responseCode mustEqual NOT_FOUND
        response.message must include("NOT_FOUND")
      }
    }

    "throw Upstream4XX for FORBIDDEN - 403" in {

      server.stubFor(
        get(urlEqualTo(getAftOverviewUrl))
          .willReturn(
            forbidden
              .withBody(errorResponse("FORBIDDEN"))
          )
      )
      recoverToExceptionIf[UpstreamErrorResponse](connector.getAftOverview(pstr, startDt, endDate)) map {
        ex =>
          ex.statusCode mustBe FORBIDDEN
          ex.message must include("FORBIDDEN")
      }
    }

    "throw Upstream5XX for INTERNAL SERVER ERROR - 500" in {

      server.stubFor(
        get(urlEqualTo(getAftOverviewUrl))
          .willReturn(
            serverError
              .withBody(errorResponse("SERVER_ERROR"))
          )
      )

      recoverToExceptionIf[UpstreamErrorResponse](connector.getAftOverview(pstr, startDt, endDate)) map {
        ex =>
          ex.statusCode mustBe INTERNAL_SERVER_ERROR
          ex.message must include("SERVER_ERROR")
      }
    }
  }

  private def errorResponse(code: String): String = {
    Json.stringify(
      Json.obj(
        "code" -> code,
        "reason" -> s"Reason for $code"
      )
    )
  }

  private def seqErrorResponse(code: String): String = {
    Json.stringify(
      Json.obj(
        "failures" ->
          Json.arr(
            Json.obj(
              "code" -> code,
              "reason" -> s"Reason for $code"
            )
          )
      )
    )
  }
}

