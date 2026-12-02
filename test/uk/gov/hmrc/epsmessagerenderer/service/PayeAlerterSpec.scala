/*
 * Copyright 2026 HM Revenue & Customs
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

package uk.gov.hmrc.epsmessagerenderer.service

import org.mockito.ArgumentMatchers
import org.mockito.ArgumentMatchers.{ any, anyString, eq as meq }
import org.mockito.Mockito.{ reset, times, verify, when }
import org.scalatest.concurrent.IntegrationPatience
import play.api.http.Status.{ INTERNAL_SERVER_ERROR, LOCKED, NOT_FOUND, OK }
import play.api.libs.json.Json
import uk.gov.hmrc.domain.{ Nino, TaxIdentifier }
import uk.gov.hmrc.epsmessagerenderer.BaseSpec
import uk.gov.hmrc.epsmessagerenderer.connectors.*
import uk.gov.hmrc.epsmessagerenderer.fixtures.PayeNotificationWorkItemFixture.payeNotificationWorkItem
import uk.gov.hmrc.epsmessagerenderer.models.*
import uk.gov.hmrc.epsmessagerenderer.models.nps.NpsPerson
import uk.gov.hmrc.epsmessagerenderer.models.workitem.ProcessingStatus.{ Failed, PermanentlyFailed, Succeeded }
import uk.gov.hmrc.epsmessagerenderer.util.LogCapturing
import uk.gov.hmrc.http.{ HeaderCarrier, HttpResponse }

import scala.concurrent.{ ExecutionContext, Future }

class PayeAlerterSpec extends BaseSpec with IntegrationPatience with LogCapturing {

  val mockPreferencesConnector: PreferencesConnector = mock[PreferencesConnector]
  val mockEmailConnector: EmailConnector = mock[EmailConnector]
  val mockMobileConnector: MobileConnector = mock[MobileConnector]
  val mockHodsAdapterConnector: HodsAdapterConnector = mock[HodsAdapterConnector]
  val testHeaderCarrier = HeaderCarrier()

  override protected def beforeEach(): Unit = {
    reset(mockPreferencesConnector)
    reset(mockHodsAdapterConnector)
    reset(mockEmailConnector)
    reset(mockMobileConnector)
    reset(mockMetrics)
  }

  "processNotification" must {

    "send paye alert" when {
      "an email address and person are found" in new LocalSetup {

        sut.processNotification(payeAlert).futureValue mustBe true

        verify(mockEmailConnector)
          .sendPayeAlert(
            any[String],
            any[String],
            any[Nino],
            ArgumentMatchers.eq("tax_estimate_message_alert"),
            any[Option[String]]
          )(any[HeaderCarrier])
      }

      "work item contains notice_type (CY) and parameters in PrintSuppressionAlert," +
        " an email address and person are found for the provided nino" in new LocalSetup {

          sut.processNotification(payeAlertWithNoticeTypeAndParameters()).futureValue mustBe true

          verify(mockEmailConnector)
            .sendPayeAlert(
              anyString(),
              anyString(),
              any[Nino](),
              ArgumentMatchers.eq("daily_tax_estimate_message_alert"),
              ArgumentMatchers.eq(Some("2026"))
            )(
              any[HeaderCarrier]
            )
        }

      "work item contains notice_type (CY_PLUS_1) and parameters in PrintSuppressionAlert," +
        " an email address and person are found for the provided nino" in new LocalSetup {

          sut.processNotification(payeAlertWithNoticeTypeAndParameters("CY_PLUS_1")).futureValue mustBe true

          verify(mockEmailConnector)
            .sendPayeAlert(
              anyString(),
              anyString(),
              any[Nino](),
              ArgumentMatchers.eq("annual_tax_estimate_message_alert"),
              ArgumentMatchers.eq(Some("2026"))
            )(
              any[HeaderCarrier]
            )
        }
    }

    "not send paye alert & successfully set the workItem status" when {

      "getPerson returns LOCKED (423)" in new LocalSetup {

        override def getPersonResponse: Future[HttpResponse] =
          Future.successful(HttpResponse.apply(LOCKED, empty_string))

        sut.processNotification(payeAlert).futureValue

        verify(mockEmailConnector, times(0))
          .sendPayeAlert(any[String], any[String], any[Nino], any[String], any[Option[String]])(
            any[HeaderCarrier]
          )
      }

      "getPerson returns any other status code" in new LocalSetup {

        override def getPersonResponse: Future[HttpResponse] =
          Future.successful(HttpResponse.apply(INTERNAL_SERVER_ERROR, empty_string))

        sut.processNotification(payeAlert).futureValue

        verify(mockEmailConnector, times(0))
          .sendPayeAlert(any[String], any[String], any[Nino], any[String], any[Option[String]])(any[HeaderCarrier])
      }

      "getVerifiedEmailAddress returns VerifiedEmailNotFound" in new LocalSetup {

        override def getVerifiedEmailAddressResponse: Future[VerifiedEmailAddressResponse] =
          Future.successful(VerifiedEmailNotFound("DE_ENROLLING"))

        sut.processNotification(payeAlert).futureValue

        verify(mockEmailConnector, times(0))
          .sendPayeAlert(any[String], any[String], any[Nino], any[String], any[Option[String]])(any[HeaderCarrier])
        verify(mockHodsAdapterConnector, times(1))
          .optUserOutOfPrintSuppression(any[String])(any[HeaderCarrier], any[ExecutionContext])
        verify(mockHodsAdapterConnector, times(1))
          .setWorkItemStatus(any[String], meq(NotificationStatus(PermanentlyFailed, None)))(
            any[HeaderCarrier],
            any[ExecutionContext]
          )
      }

      "getVerifiedEmailAddress returns VerifiedEmailError" in new LocalSetup {

        override def getVerifiedEmailAddressResponse: Future[VerifiedEmailAddressResponse] =
          Future.successful(VerifiedEmailError("Error reason"))

        sut.processNotification(payeAlert).futureValue

        verify(mockEmailConnector, times(0))
          .sendPayeAlert(any[String], any[String], any[Nino], any[String], any[Option[String]])(any[HeaderCarrier])
        verify(mockHodsAdapterConnector, times(1))
          .setWorkItemStatus(any[String], meq(NotificationStatus(Failed, None)))(
            any[HeaderCarrier],
            any[ExecutionContext]
          )
      }

      "getPerson returns NOT_FOUND (404)" in new LocalSetup {

        override def getPersonResponse: Future[HttpResponse] =
          Future.successful(HttpResponse.apply(NOT_FOUND, empty_string))

        sut.processNotification(payeAlert).futureValue

        verify(mockEmailConnector, times(0))
          .sendPayeAlert(any[String], any[String], any[Nino], any[String], any[Option[String]])(any[HeaderCarrier])
      }

      "getPerson returns an exception" in new LocalSetup {

        override def getPersonResponse: Future[HttpResponse] =
          Future.failed(new Exception("Something went wrong"))

        sut.processNotification(payeAlert).futureValue

        verify(mockEmailConnector, times(0))
          .sendPayeAlert(any[String], any[String], any[Nino], any[String], any[Option[String]])(any[HeaderCarrier])
      }
    }

    "send email alert request & set status to permanently-failed" when {
      "response received is 400" in new LocalSetup {
        override def sendPayeAlertResponse: Future[EmailAlertResponse] =
          Future.successful(
            EmailAlertError("Response 400")
          )

        sut.processNotification(payeAlert).futureValue mustBe true

        verify(mockHodsAdapterConnector, times(1))
          .setWorkItemStatus(any[String], meq(NotificationStatus(PermanentlyFailed, None)))(
            any[HeaderCarrier],
            any[ExecutionContext]
          )
      }
    }

    "send email alert request & set status to failed" when {
      "response received is 500" in new LocalSetup {
        override def sendPayeAlertResponse: Future[EmailAlertResponse] =
          Future.successful(
            EmailAlertError("Response 500")
          )

        sut.processNotification(payeAlert).futureValue mustBe true

        verify(mockHodsAdapterConnector, times(1))
          .setWorkItemStatus(any[String], meq(NotificationStatus(Failed, None)))(
            any[HeaderCarrier],
            any[ExecutionContext]
          )
      }
    }
  }

  "setStatus" must {

    "return true" when {
      "setWorkItemStatus returns true" in new LocalSetup {

        sut.setStatus(Succeeded, "foo").futureValue mustBe true
      }
    }

    "return false" when {
      "setWorkItemStatus returns false" in new LocalSetup {
        override def setWorkItemStatusResponse(): Future[Boolean] =
          Future.successful(false)

        sut.setStatus(Succeeded, "foo").futureValue mustBe false
      }
    }
  }

  trait LocalSetup {

    val empty_string = ""

    def getPersonResponse: Future[HttpResponse] = Future.successful {
      HttpResponse.apply(
        OK,
        Json.toJson(NpsPerson(nino.value, "Mr", "John", "Doe")).toString()
      )
    }

    def setWorkItemStatusResponse(): Future[Boolean] = Future.successful(true)

    def sut: PayeAlerter = new PayeAlerter(
      mockHodsAdapterConnector,
      mockPreferencesConnector,
      mockEmailConnector,
      mockMobileConnector,
      mockMetrics,
      auditing
    )

    val payeAlert: PayeNotificationWorkItem = payeNotificationWorkItem("AT657550C")

    def payeAlertWithNoticeTypeAndParameters(noticeType: String = "CY"): PayeNotificationWorkItem =
      payeNotificationWorkItem("AT657550", true, noticeType)

    def getVerifiedEmailAddressResponse: Future[VerifiedEmailAddressResponse] =
      Future.successful(EmailValidation("test@gmail.com"))

    def sendPayeAlertResponse: Future[EmailAlertResponse] = Future.successful(EmailAlertSuccess)

    when(
      mockPreferencesConnector.getVerifiedEmailAddress(any[TaxIdentifier])(any[HeaderCarrier], any[ExecutionContext])
    ).thenReturn(getVerifiedEmailAddressResponse)

    when(
      mockEmailConnector
        .sendPayeAlert(any[String], any[String], any[Nino], any[String], any[Option[String]])(any[HeaderCarrier])
    ).thenReturn(sendPayeAlertResponse)

    when(
      mockMobileConnector.checkAndSendNotification(any[Nino])(any[HeaderCarrier], any[ExecutionContext])
    ).thenReturn(Future.successful(()))

    when(mockHodsAdapterConnector.getPerson(any[Nino])(any[HeaderCarrier], any[ExecutionContext]))
      .thenReturn(getPersonResponse)

    when(mockHodsAdapterConnector.optUserOutOfPrintSuppression(any[String])(any[HeaderCarrier], any[ExecutionContext]))
      .thenReturn(Future.successful(true))

    when(
      mockHodsAdapterConnector
        .setWorkItemStatus(any[String], any[NotificationStatus])(any[HeaderCarrier], any[ExecutionContext])
    ).thenReturn(setWorkItemStatusResponse())
  }
}
