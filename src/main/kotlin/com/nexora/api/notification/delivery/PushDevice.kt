package com.nexora.api.notification.delivery

import com.nexora.api.common.domain.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/** Instalación de nexora-android que recibe push. [token] es el que entrega Firebase a esa instalación. */
@Entity
@Table(name = "push_devices")
class PushDevice(

    @Column(name = "user_id", nullable = false)
    var userId: UUID,

    @Column(nullable = false, length = 512)
    var token: String,

) : BaseEntity()

interface PushDeviceRepository : JpaRepository<PushDevice, UUID> {
    fun findAllByUserId(userId: UUID): List<PushDevice>
    fun countByUserId(userId: UUID): Long

    /** Upsert atómico: la app registra su token en cada arranque y dos registros a la vez no deben chocar. */
    @Modifying
    @Query(
        value = """
            INSERT INTO push_devices (id, user_id, token, created_at, updated_at, created_by)
            VALUES (gen_random_uuid(), :userId, :token, now(), now(), :userId)
            ON CONFLICT (token) DO UPDATE SET user_id = :userId, updated_at = now()
        """,
        nativeQuery = true,
    )
    fun upsert(userId: UUID, token: String)

    @Modifying
    @Query("delete from PushDevice d where d.userId = :userId and d.token = :token")
    fun deleteToken(userId: UUID, token: String)
}

@Service
class PushDeviceService(private val repository: PushDeviceRepository) {

    /** Si el token era de otro usuario pasa a [userId]: en ese teléfono ahora hay otra sesión. */
    @Transactional
    fun register(userId: UUID, token: String) = repository.upsert(userId, token)

    @Transactional
    fun unregister(userId: UUID, token: String) = repository.deleteToken(userId, token)

    fun forUser(userId: UUID): List<PushDevice> = repository.findAllByUserId(userId)

    fun countForUser(userId: UUID): Long = repository.countByUserId(userId)
}
