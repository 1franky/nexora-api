-- B16: metas de ahorro. Ver plan-metas-ahorro.md (raíz del workspace).
--
-- Una meta ("$24,000 en 2027 a la cuenta de ahorro X") se reparte en
-- periodos (fechas de aportación: quincenal o mensual) y casillas (montos
-- en pesos enteros que suman la meta). Según la estrategia, la casilla se
-- asigna al periodo al crear (fijo / escalera), al pagar (tablero) o al
-- girar la ruleta. Cada aportación es una transferencia manual de una
-- cuenta de origen elegida al momento a la cuenta destino fija de la meta.
--
-- Invariante: suma de las casillas = target_amount. Las casillas pagadas
-- valen lo aportado; un pago de más o de menos se reparte en las pendientes.

CREATE TABLE savings_goals (
    id              UUID            PRIMARY KEY,
    user_id         UUID            NOT NULL REFERENCES users (id),
    account_id      UUID            NOT NULL REFERENCES accounts (id),
    name            VARCHAR(120)    NOT NULL,
    target_amount   NUMERIC(19, 4)  NOT NULL CHECK (target_amount > 0),
    frequency       VARCHAR(20)     NOT NULL CHECK (frequency IN ('SEMIMONTHLY', 'MONTHLY')),
    day_of_month    INTEGER         CHECK (day_of_month BETWEEN 1 AND 31),
    start_date      DATE            NOT NULL,
    end_date        DATE            NOT NULL,
    strategy        VARCHAR(20)     NOT NULL CHECK (strategy IN (
                        'FIXED', 'LADDER_UP', 'LADDER_DOWN', 'LADDER_SHUFFLED', 'BOARD', 'ROULETTE')),
    ladder_step     NUMERIC(19, 4),
    seed            INTEGER,
    status          VARCHAR(20)     NOT NULL CHECK (status IN ('ACTIVE', 'COMPLETED', 'CANCELLED')),
    created_at      TIMESTAMPTZ     NOT NULL,
    updated_at      TIMESTAMPTZ     NOT NULL,
    created_by      UUID            REFERENCES users (id),
    -- El día solo aplica (y es obligatorio) para la frecuencia mensual.
    CHECK ((frequency = 'MONTHLY') = (day_of_month IS NOT NULL)),
    CHECK (end_date >= start_date)
);

CREATE INDEX idx_savings_goals_user ON savings_goals (user_id);

CREATE TABLE savings_goal_periods (
    id              UUID            PRIMARY KEY,
    goal_id         UUID            NOT NULL REFERENCES savings_goals (id),
    number          INTEGER         NOT NULL,
    due_date        DATE            NOT NULL,
    status          VARCHAR(20)     NOT NULL CHECK (status IN ('PENDING', 'PAID', 'COVERED')),
    cell_id         UUID,
    created_at      TIMESTAMPTZ     NOT NULL,
    updated_at      TIMESTAMPTZ     NOT NULL,
    created_by      UUID            REFERENCES users (id),
    UNIQUE (goal_id, number)
);

CREATE INDEX idx_savings_goal_periods_due ON savings_goal_periods (due_date) WHERE status = 'PENDING';

CREATE TABLE savings_goal_cells (
    id              UUID            PRIMARY KEY,
    goal_id         UUID            NOT NULL REFERENCES savings_goals (id),
    position        INTEGER         NOT NULL,
    amount          NUMERIC(19, 4)  NOT NULL CHECK (amount >= 0),
    status          VARCHAR(20)     NOT NULL CHECK (status IN ('PENDING', 'PAID', 'COVERED')),
    period_id       UUID            REFERENCES savings_goal_periods (id),
    created_at      TIMESTAMPTZ     NOT NULL,
    updated_at      TIMESTAMPTZ     NOT NULL,
    created_by      UUID            REFERENCES users (id),
    UNIQUE (goal_id, position)
);

ALTER TABLE savings_goal_periods ADD CONSTRAINT fk_savings_goal_periods_cell
    FOREIGN KEY (cell_id) REFERENCES savings_goal_cells (id);

CREATE TABLE savings_contributions (
    id                  UUID            PRIMARY KEY,
    goal_id             UUID            NOT NULL REFERENCES savings_goals (id),
    period_id           UUID            NOT NULL REFERENCES savings_goal_periods (id),
    cell_id             UUID            NOT NULL REFERENCES savings_goal_cells (id),
    from_account_id     UUID            NOT NULL REFERENCES accounts (id),
    amount              NUMERIC(19, 4)  NOT NULL CHECK (amount > 0),
    date                DATE            NOT NULL,
    transfer_group_id   UUID            NOT NULL,
    created_at          TIMESTAMPTZ     NOT NULL,
    updated_at          TIMESTAMPTZ     NOT NULL,
    created_by          UUID            REFERENCES users (id)
);

CREATE INDEX idx_savings_contributions_goal ON savings_contributions (goal_id);

-- Transferencias que son aportaciones a una meta (distintivo "Meta"; no se borran desde Movimientos).
ALTER TABLE transactions ADD COLUMN savings_goal_id UUID REFERENCES savings_goals (id);
CREATE INDEX idx_transactions_savings_goal ON transactions (savings_goal_id) WHERE savings_goal_id IS NOT NULL;

ALTER TABLE notifications DROP CONSTRAINT notifications_type_check;

ALTER TABLE notifications ADD CONSTRAINT notifications_type_check CHECK (type IN (
    'PAYMENT_DUE', 'PAYMENT_DUE_SOON', 'PAYMENT_OVERDUE',
    'INSTALLMENT_DUE', 'BUDGET_NEAR_LIMIT', 'BUDGET_EXCEEDED', 'UNUSUAL_EXPENSE',
    'SAT_SYNC_COMPLETED', 'SAT_SYNC_FAILED',
    'SCHEDULED_CHARGE_POSTED', 'SCHEDULED_CHARGE_FAILED',
    'SAVINGS_CONTRIBUTION_DUE_SOON', 'SAVINGS_CONTRIBUTION_DUE', 'SAVINGS_GOAL_COMPLETED'
));
