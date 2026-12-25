package platform.pos.api.access

import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import platform.pos.api.contract.office.CredentialsDto
import platform.pos.api.contract.office.CurrentUserDto
import platform.pos.api.contract.office.InvitationDto
import platform.pos.api.contract.office.InvitationRequestDto
import platform.pos.api.contract.office.IssuedInvitationDto
import platform.pos.api.contract.office.NewPasswordDto
import platform.pos.api.contract.office.SessionApi
import platform.pos.api.contract.office.UserDto
import platform.pos.api.contract.office.UsersApi
import platform.pos.api.platform.OFFICE_API
import java.util.UUID

@RestController
@RequestMapping(OFFICE_API)
class SessionController(
    private val passwords: Passwords,
    private val sessions: OfficeSessions,
    private val users: Users,
    private val principal: CurrentPrincipal,
    private val network: ClientNetwork,
    private val request: HttpServletRequest,
) : SessionApi {
    override fun signIn(credentialsDto: CredentialsDto): CurrentUserDto {
        val account = passwords.authenticate(credentialsDto.email, credentialsDto.password, network.of(request))
        sessions.start(request, account.merchantId, account.userId)
        return users.current(account.merchantId, account.userId)
    }

    override fun getCurrentUser(): CurrentUserDto = principal.office().let { users.current(it.merchantId, it.userId) }

    override fun signOut() {
        request.getSession(false)?.invalidate()
    }

    override fun getInvitation(token: String): InvitationDto = users.invitation(token)

    override fun acceptInvitation(token: String, newPasswordDto: NewPasswordDto) =
        users.accept(token, newPasswordDto.password)
}

@RestController
@RequestMapping(OFFICE_API)
class UsersController(private val users: Users, private val principal: CurrentPrincipal) : UsersApi {
    override fun listUsers(): List<UserDto> = users.list(principal.office())

    override fun inviteUser(invitationRequestDto: InvitationRequestDto): IssuedInvitationDto =
        users.invite(principal.office(), invitationRequestDto)

    override fun removeUser(userId: UUID) = users.remove(principal.office(), userId)
}
