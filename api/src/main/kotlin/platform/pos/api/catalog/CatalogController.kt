package platform.pos.api.catalog

import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import platform.pos.api.access.CurrentPrincipal
import platform.pos.api.contract.office.CatalogApi
import platform.pos.api.contract.office.PriceBookChangeDto
import platform.pos.api.contract.office.StoreTaxesDto
import platform.pos.api.platform.OFFICE_API
import java.util.UUID

@RestController
@RequestMapping(OFFICE_API)
class CatalogController(private val catalog: Catalog, private val principal: CurrentPrincipal) : CatalogApi {
    override fun getTaxes(storeId: UUID): StoreTaxesDto = catalog.taxes(principal.office(), storeId)

    override fun setTaxes(storeId: UUID, storeTaxesDto: StoreTaxesDto): PriceBookChangeDto =
        catalog.setTaxes(principal.office(), storeId, storeTaxesDto)
}
