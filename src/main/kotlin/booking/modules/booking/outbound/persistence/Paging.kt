package booking.modules.booking.outbound.persistence

import booking.platform.infrastructure.persistence.Db
import kotlinx.coroutines.flow.flow
import org.jetbrains.exposed.v1.jdbc.Query
import za.skadush.framework.config.PaginationProperties
import za.skadush.framework.models.PageResponse
import za.skadush.framework.models.PageWindow
import za.skadush.framework.models.Paginator
import za.skadush.framework.models.SortSpec

private const val DEFAULT_PAGE_SIZE = 10
private const val MAX_PAGE_SIZE = 200

private val paginator = Paginator(PaginationProperties(DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE))

/**
 * One page of a list: [rows] reads the rows of the window and [total] counts them all, each in its own read
 * transaction. A size outside 1 to 200 or a negative page is 409 `invalid_page_size` or `invalid_page_number`.
 *
 * Every list a repository returns goes through here, so no query reads more than one page of rows.
 */
suspend fun <D> Db.page(
    page: Int?,
    size: Int?,
    sort: SortSpec,
    rows: ReadTx.(PageWindow) -> List<D>,
    total: ReadTx.() -> Long,
): PageResponse<D> = paginator.page(
    page = page,
    size = size,
    sort = sort,
    find = { window -> flow { reading { rows(window) }.forEach { emit(it) } } },
    count = { reading(total) },
) { it }

/** This query cut to [window]. */
fun Query.window(window: PageWindow): Query = limit(window.size).offset(window.offset)
