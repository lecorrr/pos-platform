package platform.pos.api.stores

import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import platform.pos.api.access.CurrentPrincipal
import platform.pos.api.contract.office.StoreDto
import platform.pos.api.contract.office.StoreRequestDto
import platform.pos.api.contract.office.StoresApi
import platform.pos.api.platform.OFFICE_API

@RestController
@RequestMapping(OFFICE_API)
class StoresController(private val stores: Stores, private val principal: CurrentPrincipal) : StoresApi {
    override fun listStores(): List<StoreDto> = stores.list(principal.office())

    override fun createStore(storeRequestDto: StoreRequestDto): StoreDto =
        stores.create(principal.office(), storeRequestDto)
}
