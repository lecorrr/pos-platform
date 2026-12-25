package platform.pos.api.discrepancies

import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import platform.pos.api.access.CurrentPrincipal
import platform.pos.api.contract.office.ClosingRequestDto
import platform.pos.api.contract.office.DiscrepanciesApi
import platform.pos.api.contract.office.DiscrepancyDto
import platform.pos.api.contract.office.DiscrepancyPageDto
import platform.pos.api.platform.OFFICE_API
import java.util.UUID

@RestController
@RequestMapping(OFFICE_API)
class DiscrepanciesController(private val discrepancies: Discrepancies, private val principal: CurrentPrincipal) :
    DiscrepanciesApi {
    override fun listDiscrepancies(open: Boolean, after: String?, limit: Int): DiscrepancyPageDto =
        discrepancies.list(principal.office(), open, after, limit)

    override fun closeDiscrepancy(discrepancyId: UUID, closingRequestDto: ClosingRequestDto): DiscrepancyDto =
        discrepancies.close(principal.office(), discrepancyId, closingRequestDto.note)
}
