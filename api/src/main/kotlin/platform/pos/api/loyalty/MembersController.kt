package platform.pos.api.loyalty

import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import platform.pos.api.access.CurrentPrincipal
import platform.pos.api.contract.register.MemberDto
import platform.pos.api.contract.register.MemberLookupDto
import platform.pos.api.contract.register.MemberRequestDto
import platform.pos.api.contract.register.MembersApi
import platform.pos.api.platform.REGISTER_API

@RestController
@RequestMapping(REGISTER_API)
class MembersController(private val members: Members, private val principal: CurrentPrincipal) : MembersApi {
    override fun findMember(memberLookupDto: MemberLookupDto): MemberDto =
        members.find(principal.register().merchantId, memberLookupDto.phone)

    override fun joinMember(memberRequestDto: MemberRequestDto): MemberDto =
        members.join(principal.register(), memberRequestDto)
}
