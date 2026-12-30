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

import com.google.inject.Inject
import config.AppConfig

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.UUID.randomUUID

class HeaderUtils @Inject()(config: AppConfig) {

  val maxLengthCorrelationIdIF = 36

  private lazy val hipAuthorization: String = {
    val credentials = s"${config.hipClientId}:${config.hipSecret}"
    "Basic " + Base64.getEncoder.encodeToString(credentials.getBytes(StandardCharsets.UTF_8))
  }

  def hipHeaders: Seq[(String, String)] = Seq(
    "Authorization" -> hipAuthorization,
    "correlationid" -> getCorrelationId,
    "X-Originating-System" -> "MDTP",
    "X-Transmitting-System" -> "HIP",
    "X-Receipt-Date" -> Instant.now().truncatedTo(ChronoUnit.SECONDS).toString
  )

  def desHeader: Seq[(String, String)] =
    Seq("Environment" -> config.desEnvironment, "Authorization" -> config.authorization,
      "Content-Type" -> "application/json", "CorrelationId" -> getCorrelationId)

  def integrationFrameworkHeader: Seq[(String, String)] =
    Seq("Environment" -> config.integrationframeworkEnvironment,
      "Authorization" -> config.integrationframeworkAuthorization,
      "Content-Type" -> "application/json", "CorrelationId" -> getCorrelationId)

  def getCorrelationId: String = randomUUID.toString.slice(0, maxLengthCorrelationIdIF)
}
