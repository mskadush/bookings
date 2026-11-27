package booking

import booking.modules.booking.domain.MailDeliveryService
import booking.modules.booking.inbound.events.BookingListener
import booking.modules.booking.outbound.mail.SendGridClient
import booking.platform.infrastructure.config.AppConfig
import booking.platform.infrastructure.persistence.connect

/** Outbox worker entry point: config, then the listener loop. */
fun main() {
    val cfg = AppConfig.load()
    val sendGrid = SendGridClient(cfg.sendgrid.url, cfg.sendgrid.apiKey, cfg.mail.from)
    BookingListener(MailDeliveryService(connect(cfg.db), sendGrid)).run()
}
