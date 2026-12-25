package platform.pos.api.loyalty

import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import platform.pos.api.access.CurrentPrincipal
import platform.pos.api.contract.office.CustomersApi
import platform.pos.api.contract.register.MemberDto
import platform.pos.api.contract.register.MemberLookupDto
import platform.pos.api.contract.register.MemberRequestDto
import platform.pos.api.contract.register.MembersApi
import platform.pos.api.contract.register.RedemptionDto
import platform.pos.api.contract.register.RedemptionRequestDto
import platform.pos.api.platform.OFFICE_API
import platform.pos.api.platform.REGISTER_API
import java.util.UUID
import platform.pos.api.contract.office.MemberDto as OfficeMemberDto
import platform.pos.api.contract.office.MemberLookupDto as OfficeMemberLookupDto

@RestController
@RequestMapping(REGISTER_API)
class MembersController(private val members: Members, private val principal: CurrentPrincipal) : MembersApi {
    override fun findMember(memberLookupDto: MemberLookupDto): MemberDto =
        members.find(principal.register().merchantId, memberLookupDto.phone)

    override fun joinMember(memberRequestDto: MemberRequestDto): MemberDto =
        members.join(principal.register(), memberRequestDto)

    override fun redeemPoints(redemptionId: UUID, redemptionRequestDto: RedemptionRequestDto): RedemptionDto =
        members.redeem(principal.register(), redemptionId, redemptionRequestDto)
}

@RestController
@RequestMapping(OFFICE_API)
class CustomersController(private val members: Members, private val principal: CurrentPrincipal) : CustomersApi {
    override fun findCustomer(memberLookupDto: OfficeMemberLookupDto): OfficeMemberDto =
        members.find(principal.office().merchantId, memberLookupDto.phone).let {
            OfficeMemberDto(it.memberId, it.name, it.points)
        }

    override fun forgetMember(memberId: UUID) = members.forget(principal.office(), memberId)
}
