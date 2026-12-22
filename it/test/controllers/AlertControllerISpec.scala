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

package controllers

import com.github.tomakehurst.wiremock.client.WireMock.*
import com.github.tomakehurst.wiremock.http.Fault
import play.api.Application
import play.api.http.Status.{ ACCEPTED, NO_CONTENT }
import play.api.inject.guice.GuiceApplicationBuilder
import play.api.libs.json.Json
import play.api.test.Helpers.*
import play.api.test.{ FakeHeaders, FakeRequest }
import uk.gov.hmrc.epsmessagerenderer.models.{ EmailAlert, EmailValidation, IdentifierStatus, NotificationStatus }
import uk.gov.hmrc.epsmessagerenderer.models.nps.NpsPerson
import uk.gov.hmrc.epsmessagerenderer.models.workitem.ProcessingStatus
import uk.gov.hmrc.epsmessagerenderer.models.workitem.ProcessingStatus.{ Failed, PermanentlyFailed, Succeeded }
import utils.IntegrationSpec

class AlertControllerISpec extends IntegrationSpec {

  private val processNotificationUrl = "/eps-message-renderer/process-notification"
  private val preferencesPersonUrl = s"/eps-hods-adapter/preferences/person/${generatedNino.nino}"
  private val preferencesVerifiedEmailUrl =
    s"/preferences/verified-email?regime=paye&taxId=${generatedNino.nino}"
  private val emailUrl = "/hmrc/email"
  private val mobileNotificationUrl = s"/is-registered/nino/${generatedNino.nino}"
  private val mobileNotificationSendUrl = "/send/p2"
  private val statusUrl =
    "/eps-hods-adapter/preferences/alert/print-suppression/123456/status"

  private def processNotificationRequest = FakeRequest(
    method = "POST",
    uri = processNotificationUrl,
    headers = FakeHeaders(),
    body = Json.parse(
      s"""
         |{
         |  "id":"123456",
         |  "modifiedDetails":{
         |    "createdAt":"2025-05-01T13:07:02.000Z",
         |    "lastUpdated":"2025-05-01T13:07:02.000Z"
         |  },
         |  "failures":0,
         |  "alerts":{
         |    "alert":{
         |      "identifier":{"id_type":"nino","value":"${generatedNino.nino}"},
         |      "hod_id":"nps",
         |      "template_id":"0004",
         |      "parameters":{"taxYear":"2027"},
         |      "notice_type":"CY_PLUS_1"
         |    }
         |  },
         |  "statusUrl":"$statusUrl"
         |}
         |""".stripMargin
    )
  )

  private def stubPreferencesPerson(status: Int = OK): Unit =
    server.stubFor(
      get(urlEqualTo(preferencesPersonUrl))
        .willReturn(
          if (status == OK)
            ok(
              Json
                .toJson(
                  NpsPerson(generatedNino.value, "Mr", "John", "Smith")
                )
                .toString
            )
          else
            aResponse().withStatus(status)
        )
    )

  private def stubVerifiedEmail(status: Int = OK): Unit =
    server.stubFor(
      get(urlEqualTo(preferencesVerifiedEmailUrl))
        .willReturn(
          if (status == OK)
            ok(Json.toJson(EmailValidation("test@digital.gov.uk")).toString)
          else
            aResponse().withStatus(status)
        )
    )

  private def stubEmail(status: Int = ACCEPTED): Unit =
    server.stubFor(
      post(urlEqualTo(emailUrl))
        .willReturn(aResponse().withStatus(status))
    )

  private def stubMobileNotification(): Unit = {
    server.stubFor(
      get(urlEqualTo(mobileNotificationUrl))
        .willReturn(ok(Json.toJson(IdentifierStatus(true)).toString))
    )

    server.stubFor(
      post(urlEqualTo(mobileNotificationSendUrl))
        .willReturn(ok())
    )
  }

  private def stubStatus(status: Int = NO_CONTENT): Unit =
    server.stubFor(
      post(urlEqualTo(statusUrl))
        .willReturn(aResponse().withStatus(status))
    )

  private def stubSuccessfulDependencies(): Unit = {
    stubPreferencesPerson()
    stubVerifiedEmail()
    stubEmail()
    stubMobileNotification()
    stubStatus()
  }

  private def stubException(method: String, url: String): Unit =
    server.stubFor(
      request(method, urlEqualTo(url))
        .willReturn(
          aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)
        )
    )

  private def verifyStatusUpdate(expectedStatus: ProcessingStatus): Unit =
    server.verify(
      postRequestedFor(urlEqualTo(statusUrl))
        .withRequestBody(
          equalToJson(
            Json.toJson(NotificationStatus(expectedStatus, None)).toString
          )
        )
    )

  "/eps-message-renderer/process-notification - Preferences Person" must {

    "return ACCEPTED and mark notification as Succeeded when Person returns OK" in {
      server.resetAll()
      stubSuccessfulDependencies()

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe ACCEPTED

      verifyStatusUpdate(Succeeded)
    }

    "return ACCEPTED and mark notification as PermanentlyFailed when Person returns NOT_FOUND" in {
      server.resetAll()
      stubPreferencesPerson(NOT_FOUND)
      stubStatus()

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe ACCEPTED

      verifyStatusUpdate(PermanentlyFailed)
    }

    "return ACCEPTED and mark notification as Failed when Person returns BAD_REQUEST" in {
      server.resetAll()
      stubPreferencesPerson(BAD_REQUEST)
      stubStatus()

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe ACCEPTED

      verifyStatusUpdate(Failed)
    }

    "return ACCEPTED and mark notification as Failed when Person throws an exception" in {
      server.resetAll()
      stubException("GET", preferencesPersonUrl)
      stubStatus()

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe ACCEPTED

      verifyStatusUpdate(Failed)
    }

    "return ACCEPTED and mark notification as Failed when Person returns invalid JSON" in {
      server.resetAll()

      server.stubFor(
        get(urlEqualTo(preferencesPersonUrl))
          .willReturn(ok("invalid-json"))
      )

      stubStatus()

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe ACCEPTED

      verifyStatusUpdate(Failed)
    }
  }

  "/eps-message-renderer/process-notification - Preferences Verified Email" must {

    "return ACCEPTED and mark notification as Succeeded when verified email returns OK" in {
      server.resetAll()
      stubPreferencesPerson()
      stubVerifiedEmail()
      stubEmail()
      stubMobileNotification()
      stubStatus()

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe ACCEPTED

      verifyStatusUpdate(Succeeded)
    }

    "return ACCEPTED and mark notification as PermanentlyFailed when verified email returns NOT_FOUND" in {
      server.resetAll()
      stubPreferencesPerson()
      stubVerifiedEmail(NOT_FOUND)
      stubStatus()

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe ACCEPTED

      verifyStatusUpdate(PermanentlyFailed)
    }

    "return ACCEPTED and mark notification as Failed when verified email returns BAD_REQUEST" in {
      server.resetAll()
      stubPreferencesPerson()
      stubVerifiedEmail(BAD_REQUEST)
      stubStatus()

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe ACCEPTED

      verifyStatusUpdate(Failed)
    }

    "return ACCEPTED and mark notification as Failed when verified email throws an exception" in {
      server.resetAll()
      stubPreferencesPerson()
      stubException("GET", preferencesVerifiedEmailUrl)
      stubStatus()

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe ACCEPTED

      verifyStatusUpdate(Failed)
    }

    "return ACCEPTED and mark notification as Failed when verified email returns invalid JSON" in {
      server.resetAll()
      stubPreferencesPerson()

      server.stubFor(
        get(urlEqualTo(preferencesVerifiedEmailUrl))
          .willReturn(ok("invalid-json"))
      )

      stubStatus()

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe ACCEPTED

      verifyStatusUpdate(Failed)
    }
  }

  "/eps-message-renderer/process-notification - HMRC Email" must {

    "return ACCEPTED and mark notification as Succeeded when email returns ACCEPTED" in {
      server.resetAll()
      stubSuccessfulDependencies()

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe ACCEPTED

      verifyStatusUpdate(Succeeded)
    }

    "return ACCEPTED and mark notification as Failed when email returns NOT_FOUND" in {
      server.resetAll()
      stubPreferencesPerson()
      stubVerifiedEmail()
      stubEmail(NOT_FOUND)
      stubStatus()

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe ACCEPTED

      verifyStatusUpdate(Failed)
    }

    "return ACCEPTED and mark notification as PermanentlyFailed when email returns BAD_REQUEST" in {
      server.resetAll()
      stubPreferencesPerson()
      stubVerifiedEmail()
      stubEmail(BAD_REQUEST)
      stubStatus()

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe ACCEPTED

      verifyStatusUpdate(PermanentlyFailed)
    }

    "return ACCEPTED and mark notification as Failed when email throws an exception" in {
      server.resetAll()
      stubPreferencesPerson()
      stubVerifiedEmail()
      stubException("POST", emailUrl)
      stubStatus()

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe ACCEPTED

      verifyStatusUpdate(Failed)
    }
  }

  "/eps-message-renderer/process-notification - Print Suppression Status" must {

    "return ACCEPTED when status update succeeds" in {
      server.resetAll()
      stubSuccessfulDependencies()

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe ACCEPTED

      verifyStatusUpdate(Succeeded)
    }

    "return INTERNAL_SERVER_ERROR when status update returns NOT_FOUND" in {
      server.resetAll()
      stubPreferencesPerson()
      stubVerifiedEmail()
      stubEmail()
      stubMobileNotification()
      stubStatus(NOT_FOUND)

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe INTERNAL_SERVER_ERROR
    }

    "return INTERNAL_SERVER_ERROR when status update returns BAD_REQUEST" in {
      server.resetAll()
      stubPreferencesPerson()
      stubVerifiedEmail()
      stubEmail()
      stubMobileNotification()
      stubStatus(BAD_REQUEST)

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe INTERNAL_SERVER_ERROR
    }

    "return INTERNAL_SERVER_ERROR when status update throws an exception" in {
      server.resetAll()
      stubPreferencesPerson()
      stubVerifiedEmail()
      stubEmail()
      stubMobileNotification()
      stubException("POST", statusUrl)

      val result = route(app, processNotificationRequest).get

      play.api.test.Helpers.status(result) mustBe INTERNAL_SERVER_ERROR
    }
  }

  override def fakeApplication(): Application =
    GuiceApplicationBuilder()
      .configure(
        "microservice.services.auth.port"                                    -> server.port(),
        "microservice.services.citizen-details.port"                         -> server.port(),
        "microservice.services.hods-adapter.host"                            -> "localhost",
        "microservice.services.hods-adapter.port"                            -> server.port(),
        "microservice.services.email.port"                                   -> server.port(),
        "microservice.services.email.host"                                   -> "localhost",
        "microservice.services.mobile-push-notifications-orchestration.host" -> "localhost",
        "microservice.services.mobile-push-notifications-orchestration.port" -> server.port(),
        "microservice.services.preferences.host"                             -> "localhost",
        "microservice.services.preferences.port"                             -> server.port()
      )
      .build()
}
