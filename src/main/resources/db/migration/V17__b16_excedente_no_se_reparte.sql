-- B16: lo aportado de más ya no se descuenta de las aportaciones pendientes
-- (plan-metas-ahorro.md, regla 5). Cada aportación guarda qué parte del plan
-- cubrió, para que al borrarla la casilla recupere ese monto y no el excedente.
--
-- Invariante nuevo: planned_amount de las aportaciones + casillas pendientes = meta
-- (salvo cuando un excedente previo cubre un faltante de la última casilla).

ALTER TABLE savings_contributions ADD COLUMN planned_amount NUMERIC(19, 4);

-- Hasta ahora toda diferencia se repartía, así que cada aportación cubrió lo que se aportó...
UPDATE savings_contributions SET planned_amount = amount;

-- ...excepto la que completó una meta pasándose del total: lo que sobró no cubrió nada.
UPDATE savings_contributions c
SET planned_amount = GREATEST(c.amount - excess.surplus, 0)
FROM (
    SELECT g.id AS goal_id,
           SUM(sc.amount) - g.target_amount AS surplus,
           (ARRAY_AGG(sc.id ORDER BY sc.created_at DESC))[1] AS last_contribution_id
    FROM savings_goals g
    JOIN savings_contributions sc ON sc.goal_id = g.id
    GROUP BY g.id, g.target_amount
    HAVING SUM(sc.amount) > g.target_amount
) excess
WHERE c.id = excess.last_contribution_id;

ALTER TABLE savings_contributions ALTER COLUMN planned_amount SET NOT NULL;
ALTER TABLE savings_contributions ADD CONSTRAINT savings_contributions_planned_amount_check CHECK (planned_amount >= 0);
