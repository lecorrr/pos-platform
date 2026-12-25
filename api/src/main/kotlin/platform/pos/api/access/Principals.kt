package platform.pos.api.access

import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Component
import platform.pos.api.contract.office.RoleDto
import platform.pos.api.platform.ApiProblem
import java.util.UUID

/** Who sent a request. */
sealed interface Principal {
    val merchantId: UUID
    val id: UUID
}

/** A till, known by its token. */
data class RegisterPrincipal(override val merchantId: UUID, val registerId: UUID) : Principal {
    override val id: UUID get() = registerId
}

/** A person in the back office. */
data class OfficePrincipal(override val merchantId: UUID, val userId: UUID, val role: RoleDto) : Principal {
    override val id: UUID get() = userId

    fun requireOwner() {
        if (role != RoleDto.OWNER) throw ApiProblem.ownersOnly()
    }
}

/**
 * Who sent the current request. The merchant always comes from here, never from an address or a body: an id in there
 * is only a claim.
 */
@Component
class CurrentPrincipal {
    fun register(): RegisterPrincipal = principal()

    fun office(): OfficePrincipal = principal()

    private inline fun <reified T> principal(): T =
        checkNotNull(SecurityContextHolder.getContext().authentication?.principal as? T) {
            "This route was reached without a ${T::class.simpleName}, so its access rule is missing"
        }
}
