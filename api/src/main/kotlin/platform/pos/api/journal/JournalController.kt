package platform.pos.api.journal

import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import platform.pos.api.access.CurrentPrincipal
import platform.pos.api.contract.register.JournalApi
import platform.pos.api.contract.register.JournalBatchDto
import platform.pos.api.contract.register.JournalReceiptDto
import platform.pos.api.platform.REGISTER_API

@RestController
@RequestMapping(REGISTER_API)
class JournalController(private val journal: Journal, private val principal: CurrentPrincipal) : JournalApi {
    override fun appendJournal(journalBatchDto: JournalBatchDto): JournalReceiptDto =
        journal.append(principal.register(), journalBatchDto.entries)
}
