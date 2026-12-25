package platform.pos.api.journal

import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import platform.pos.api.access.CurrentPrincipal
import platform.pos.api.contract.office.DiscrepancyDto
import platform.pos.api.contract.office.QuarantineApi
import platform.pos.api.contract.register.JournalApi
import platform.pos.api.contract.register.JournalBatchDto
import platform.pos.api.contract.register.JournalReceiptDto
import platform.pos.api.platform.OFFICE_API
import platform.pos.api.platform.REGISTER_API
import java.util.UUID

@RestController
@RequestMapping(REGISTER_API)
class JournalController(private val journal: Journal, private val principal: CurrentPrincipal) : JournalApi {
    override fun appendJournal(journalBatchDto: JournalBatchDto): JournalReceiptDto =
        journal.append(principal.register(), journalBatchDto.entries)
}

@RestController
@RequestMapping(OFFICE_API)
class QuarantineController(private val journal: Journal, private val principal: CurrentPrincipal) : QuarantineApi {
    override fun retryQuarantinedEntry(discrepancyId: UUID): DiscrepancyDto =
        journal.retry(principal.office(), discrepancyId)
}
