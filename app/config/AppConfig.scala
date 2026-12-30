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

package config

import play.api.Configuration
import uk.gov.hmrc.play.bootstrap.config.ServicesConfig

import javax.inject.{Inject, Singleton}
import scala.concurrent.duration.Duration

@Singleton
class AppConfig @Inject()(config: Configuration, servicesConfig: ServicesConfig, runModeConfiguration: Configuration) {

  val ifsTimeout: Duration = config.get[Duration]("ifs.timeout")

  lazy val appName: String = config.get[String](path = "appName")

  private val baseUrlPensionsScheme = servicesConfig.baseUrl(serviceName = "pensions-scheme")

  private val ifURL: String = servicesConfig.baseUrl(serviceName = "if-hod")
  private val hipURL: String = servicesConfig.baseUrl(serviceName = "hip")
  val hipClientId: String = config.get[String]("microservice.services.hip.clientId")
  val hipSecret: String = config.get[String]("microservice.services.hip.secret")
  val hipTimeout: Duration = config.get[Duration]("microservice.services.hip.timeout")

  lazy val desEnvironment: String = runModeConfiguration.getOptional[String]("microservice.services.des-hod.env").getOrElse("local")
  lazy val authorization: String = "Bearer " + runModeConfiguration.getOptional[String]("microservice.services.des-hod.authorizationToken").getOrElse("local")

  val mongoDBAFTBatchesUserDataBatchSize: Int = config.get[Int](path = "mongodb.aft-cache.aft-batches.userDataBatchSize")
  val mongoDBAFTBatchesCollectionName: String = config.get[String](path = "mongodb.aft-cache.aft-batches.name")
  val mongoDBAFTBatchesTTL: Int = config.get[Int](path = "mongodb.aft-cache.aft-batches.timeToLiveInSeconds")
  val mongoDBAFTBatchesMaxTTL: Int = config.get[Int](path = "mongodb.aft-cache.aft-batches.maxTimeToLiveInSeconds")
  val mongoDBSubmitAftReturnCollectionName: String = config.get[String](path = "mongodb.aft-cache.submit-aft-return-cache.name")
  val mongoDBSubmitAftReturnTTL: Long = config.get[Long](path = "mongodb.aft-cache.submit-aft-return-cache.timeToLiveInSeconds")


  lazy val integrationframeworkEnvironment: String = runModeConfiguration.getOptional[String](
    path = "microservice.services.if-hod.env").getOrElse("local")
  lazy val integrationframeworkAuthorization: String = "Bearer " + runModeConfiguration.getOptional[String](
    path = "microservice.services.if-hod.authorizationToken").getOrElse("local")

  lazy val minimalPsaDetailsUrl: String =
    s"${servicesConfig.baseUrl("pension-administrator")}${config.get[String]("serviceUrls.minimalPsaDetails")}"

  val fileAFTReturnURL: String = s"$hipURL${config.get[String](path = "serviceUrls.file-aft-return")}"

  def getAftOverviewUrl = s"$ifURL${config.get[String](path = "serviceUrls.get-aft-overview")}"

  def getAftDetailsUrl = s"$hipURL${config.get[String](path = "serviceUrls.get-aft-details")}"

  def getAftVersionUrl = s"$ifURL${config.get[String](path = "serviceUrls.get-aft-version")}"

  def psaFinancialStatementMaxUrl = s"$hipURL${config.get[String](path = "serviceUrls.psa-financial-statement-max")}"

  def schemeFinancialStatementMaxUrl = s"$hipURL${config.get[String](path = "serviceUrls.scheme-financial-statement-max")}"

  val checkAssociationUrl: String = s"$baseUrlPensionsScheme${runModeConfiguration.underlying.getString("serviceUrls.checkPsaAssociation")}"

  val mongoEncryptionKey: Option[String] = config.getOptional[String]("mongodb.encryption.key")
}
