-- B17: notificaciones push y por email (plan-notificaciones-push-email.md).

-- La propia tabla es la cola de envío: NULL = pendiente en ese canal.
ALTER TABLE notifications ADD COLUMN push_processed_at TIMESTAMPTZ;
ALTER TABLE notifications ADD COLUMN email_processed_at TIMESTAMPTZ;

-- Lo que ya existía no se envía: al desplegar no debe salir ningún aviso viejo.
UPDATE notifications SET push_processed_at = created_at, email_processed_at = created_at;

CREATE INDEX ix_notifications_push_pending ON notifications (created_at) WHERE push_processed_at IS NULL;
CREATE INDEX ix_notifications_email_pending ON notifications (created_at) WHERE email_processed_at IS NULL;

-- Un token identifica una instalación de la app y pertenece a un solo usuario a la vez.
CREATE TABLE push_devices (
    id          UUID            PRIMARY KEY,
    user_id     UUID            NOT NULL REFERENCES users (id),
    token       VARCHAR(512)    NOT NULL,
    created_at  TIMESTAMPTZ     NOT NULL,
    updated_at  TIMESTAMPTZ     NOT NULL,
    created_by  UUID            REFERENCES users (id)
);

CREATE UNIQUE INDEX ux_push_devices_token ON push_devices (token);
CREATE INDEX ix_push_devices_user_id ON push_devices (user_id);

-- Solo se guarda lo que el usuario cambió; sin fila valen los valores por defecto (push sí, email no).
CREATE TABLE notification_preferences (
    id              UUID            PRIMARY KEY,
    user_id         UUID            NOT NULL REFERENCES users (id),
    category        VARCHAR(30)     NOT NULL CHECK (category IN (
                        'CARDS', 'BUDGETS', 'SAVINGS_GOALS', 'SCHEDULED_CHARGES', 'SAT'
                    )),
    push_enabled    BOOLEAN         NOT NULL,
    email_enabled   BOOLEAN         NOT NULL,
    created_at      TIMESTAMPTZ     NOT NULL,
    updated_at      TIMESTAMPTZ     NOT NULL,
    created_by      UUID            REFERENCES users (id)
);

CREATE UNIQUE INDEX ux_notification_preferences_user_category ON notification_preferences (user_id, category);
