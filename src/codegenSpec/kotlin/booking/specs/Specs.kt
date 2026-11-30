package booking.specs

import booking.models.Advisor
import booking.models.AppointmentType
import booking.models.Assignment
import booking.models.Booking
import booking.models.BranchSummary
import booking.models.OpeningSpan
import booking.models.Shift
import kotlinx.serialization.Serializable
import za.skadush.codegen.dsl.spec.SpecSet

private const val HTTP_MODELS = "booking.modules.booking.inbound.http.models"

/** The wire shapes the routes return: one `<X>Response` per :api-model class, each with a `toResponse()` mapper. */
object Specs : SpecSet({
    forSuffix("Response") { annotate(Serializable()) }

    classSpec(Advisor::class, suffix = "Response", version = "1.0.0") { intoPackage(HTTP_MODELS) }
    classSpec(AppointmentType::class, suffix = "Response", version = "1.0.0") { intoPackage(HTTP_MODELS) }
    classSpec(Assignment::class, suffix = "Response", version = "1.1.0") { intoPackage(HTTP_MODELS) }
    classSpec(Booking::class, suffix = "Response", version = "2.0.0") { intoPackage(HTTP_MODELS) }
    classSpec(BranchSummary::class, suffix = "Response", version = "1.0.0") { intoPackage(HTTP_MODELS) }
    classSpec(OpeningSpan::class, suffix = "Response", version = "1.0.0") { intoPackage(HTTP_MODELS) }
    classSpec(Shift::class, suffix = "Response", version = "1.0.0") { intoPackage(HTTP_MODELS) }
})
