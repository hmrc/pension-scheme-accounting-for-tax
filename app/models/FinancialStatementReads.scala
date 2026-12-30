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

package models

import play.api.libs.functional.syntax._
import play.api.libs.json._

private[models] object FinancialStatementReads {

  private def nonEmptyArray[A](itemReads: Reads[A]): Reads[Seq[A]] =
    Reads.seq(itemReads).filter(JsonValidationError("error.minLength", 1))(_.nonEmpty)

  def maximum[A](detailReads: Reads[A]): Reads[(Boolean, Seq[A])] = {
    val statement = (
      (JsPath \ "accountHeaderDetails" \ "inhibitRefundSignal").read[Boolean] and
        (JsPath \ "documentHeaderDetails").read(nonEmptyArray(detailReads))
    ).tupled

    (JsPath \ "success").read(nonEmptyArray(statement)).map { statements =>
      val (inhibitRefundSignals, documentGroups) = statements.unzip
      // AFT exposes one refund flag and indexes charges across the whole statement.
      (inhibitRefundSignals.contains(true), documentGroups.flatten)
    }
  }
}
