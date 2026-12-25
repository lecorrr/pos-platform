package platform.pos.api.stores

import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import platform.pos.api.access.CurrentPrincipal
import platform.pos.api.contract.office.EnrolmentCodeDto
import platform.pos.api.contract.office.RegisterInfoDto
import platform.pos.api.contract.office.RegisterRequestDto
import platform.pos.api.contract.office.StoreDto
import platform.pos.api.contract.office.StoreRequestDto
import platform.pos.api.contract.office.StoresApi
import platform.pos.api.contract.register.EnrolmentApi
import platform.pos.api.contract.register.EnrolmentDto
import platform.pos.api.contract.register.EnrolmentRequestDto
import platform.pos.api.contract.register.RegisterStateDto
import platform.pos.api.platform.OFFICE_API
import platform.pos.api.platform.REGISTER_API
import java.util.UUID

@RestController
@RequestMapping(OFFICE_API)
class StoresController(private val stores: Stores, private val principal: CurrentPrincipal) : StoresApi {
    override fun listStores(): List<StoreDto> = stores.list(principal.office())

    override fun createStore(storeRequestDto: StoreRequestDto): StoreDto =
        stores.create(principal.office(), storeRequestDto)

    override fun listRegisters(): List<RegisterInfoDto> = stores.listRegisters(principal.office())

    override fun createRegister(registerRequestDto: RegisterRequestDto): EnrolmentCodeDto =
        stores.createRegister(principal.office(), registerRequestDto)

    override fun issueEnrolmentCode(registerId: UUID): EnrolmentCodeDto =
        stores.issueEnrolmentCode(principal.office(), registerId)

    override fun revokeRegister(registerId: UUID) = stores.revokeRegister(principal.office(), registerId)
}

@RestController
@RequestMapping(REGISTER_API)
class EnrolmentController(private val stores: Stores, private val principal: CurrentPrincipal) : EnrolmentApi {
    override fun enrol(enrolmentRequestDto: EnrolmentRequestDto): EnrolmentDto = stores.enrol(enrolmentRequestDto.code)

    override fun getState(): RegisterStateDto = stores.state(principal.register())
}
