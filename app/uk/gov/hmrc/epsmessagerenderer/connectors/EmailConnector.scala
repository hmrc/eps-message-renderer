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

package uk.gov.hmrc.epsmessagerenderer.connectors

import play.api.Logging
import play.api.http.Status.ACCEPTED
import play.api.libs.json.Json
import play.api.libs.ws.writeableOf_JsValue
import uk.gov.hmrc.domain.Nino
import uk.gov.hmrc.epsmessagerenderer.metrics.{ HasMetrics, Metrics }
import uk.gov.hmrc.epsmessagerenderer.models.{ EmailAlert, EmailAlertError, EmailAlertResponse, EmailAlertSuccess }
import uk.gov.hmrc.epsmessagerenderer.utils.Auditing
import uk.gov.hmrc.http.HttpReads.Implicits.*
import uk.gov.hmrc.http.client.HttpClientV2
import uk.gov.hmrc.http.{ HeaderCarrier, HttpResponse, StringContextOps }
import uk.gov.hmrc.play.audit.model.EventTypes
import uk.gov.hmrc.play.bootstrap.config.ServicesConfig
import uk.gov.hmrc.play.bootstrap.metrics.Metrics as KenshooMetrics

import javax.inject.Inject
import scala.concurrent.{ ExecutionContext, Future }

class EmailConnector @Inject() (
  val metrics: KenshooMetrics,
  http: HttpClientV2,
  emailMetrics: Metrics,
  servicesConfig: ServicesConfig,
  auditing: Auditing
)(implicit ec: ExecutionContext)
    extends HasMetrics with Logging {

  private val emailServiceUrl: String = servicesConfig.baseUrl("email")

  def sendPayeAlert(
    emailAddress: String,
    taxpayersName: String,
    nino: Nino,
    templateId: String = "tax_estimate_message_alert",
    taxYear: Option[String] = None
  )(implicit
    hc: HeaderCarrier
  ): Future[EmailAlertResponse] = {

    val alert = EmailAlert(
      List(emailAddress),
      templateId,
      emailAlertParameters(taxpayersName, taxYear),
      eventUrl = None,
      tags = Map("nino" -> nino.nino, "form-type" -> "P2")
    )

    withMetricsTimer("send-paye-alert") { timer =>
      http
        .post(url"$emailServiceUrl/hmrc/email")
        .withBody(Json.toJson(alert))
        .execute[HttpResponse]
        .map {
          _.status match {
            case ACCEPTED =>
              timer.completeTimerAndIncrementSuccessCounter()
              emailMetrics.sentEmailCount() // Email queued
              auditing.createAudit(
                EventTypes.Succeeded,
                s"Sent email to: $emailAddress",
                nino
              )
              EmailAlertSuccess

            case status =>
              timer.completeTimerAndIncrementFailedCounter()
              auditing.createAudit(
                EventTypes.Failed,
                s"Failed to send email to: $emailAddress | returned $status",
                nino
              )
              EmailAlertError(s"Response received: $status")
          }
        } recover { case ex =>
        timer.completeTimerAndIncrementFailedCounter()
        logger.error(s"Failed to send email for ${nino.nino} due to ${ex.getMessage}")
        auditing.createAudit(
          EventTypes.Failed,
          s"Failed to send email due to ${ex.getMessage}",
          nino
        )
        EmailAlertError(ex.getMessage)
      }
    }
  }

  private def emailAlertParameters(taxpayersName: String, taxYear: Option[String]) =
    if (taxYear.isDefined) {
      Map("fullName" -> taxpayersName, "taxYear" -> taxYear.get)
    } else {
      Map("fullName" -> taxpayersName)
    }
}
