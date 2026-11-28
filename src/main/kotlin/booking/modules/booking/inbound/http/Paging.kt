package booking.modules.booking.inbound.http

import za.skadush.framework.config.PaginationProperties
import za.skadush.framework.models.PageResponse
import za.skadush.framework.models.Paginator

private const val DEFAULT_PAGE_SIZE = 10
private const val MAX_PAGE_SIZE = 200

private val paginator = Paginator(PaginationProperties(DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE))

/**
 * One page of this list, each row turned into its wire shape.
 *
 * A size outside 1 to 200 or a negative page is 409 `invalid_page_size` or `invalid_page_number`.
 */
 // TODO: MS - where does paging get used? this should be a hard rule for any endpoint searching for or returning a list.
internal fun <T, R> List<T>.paged(page: Int?, size: Int?, map: (T) -> R): PageResponse<R> =
    paginator.pageOf(this, page, size).map(map)
