package platform.pos.api.catalog

import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import platform.pos.api.access.CurrentPrincipal
import platform.pos.api.contract.office.CatalogApi
import platform.pos.api.contract.office.PriceBookChangeDto
import platform.pos.api.contract.office.ProductListDto
import platform.pos.api.contract.office.ProductPageDto
import platform.pos.api.contract.office.PromotionRequestDto
import platform.pos.api.contract.office.RunningPromotionDto
import platform.pos.api.contract.office.StoreTaxesDto
import platform.pos.api.contract.register.PriceBookApi
import platform.pos.api.contract.register.PriceBookChangesDto
import platform.pos.api.platform.OFFICE_API
import platform.pos.api.platform.REGISTER_API
import java.util.UUID

@RestController
@RequestMapping(OFFICE_API)
class CatalogController(private val catalog: Catalog, private val principal: CurrentPrincipal) : CatalogApi {
    override fun listProducts(search: String?, after: String?, limit: Int): ProductPageDto =
        catalog.listProducts(principal.office(), search?.ifBlank { null }, after, limit)

    override fun saveProducts(productListDto: ProductListDto): PriceBookChangeDto =
        catalog.saveProducts(principal.office(), productListDto.products)

    override fun retireProduct(productId: UUID): PriceBookChangeDto =
        catalog.retireProduct(principal.office(), productId)

    override fun listPromotions(): List<RunningPromotionDto> = catalog.listPromotions(principal.office())

    override fun startPromotion(promotionRequestDto: PromotionRequestDto): RunningPromotionDto =
        catalog.startPromotion(principal.office(), promotionRequestDto)

    override fun endPromotion(promotionId: UUID): PriceBookChangeDto =
        catalog.endPromotion(principal.office(), promotionId)

    override fun getTaxes(storeId: UUID): StoreTaxesDto = catalog.taxes(principal.office(), storeId)

    override fun setTaxes(storeId: UUID, storeTaxesDto: StoreTaxesDto): PriceBookChangeDto =
        catalog.setTaxes(principal.office(), storeId, storeTaxesDto)
}

@RestController
@RequestMapping(REGISTER_API)
class PriceBookController(private val changes: PriceBookChanges, private val principal: CurrentPrincipal) :
    PriceBookApi {
    override fun getPriceBook(since: Long): PriceBookChangesDto = changes.since(principal.register(), since)
}
