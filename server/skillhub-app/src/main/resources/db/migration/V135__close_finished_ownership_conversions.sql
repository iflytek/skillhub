-- Finish removal events whose items all reached a terminal state (REQ-DEP-09).
--
-- Before this migration the worker converted items but never wrote the event's COMPLETED status,
-- so every past removal stayed PENDING and filled the progress screen. Nothing about the
-- restriction changes here: restrictions read pending items, not the event status.

UPDATE skill_ownership_conversion c
   SET status = 'COMPLETED',
       updated_at = CURRENT_TIMESTAMP
 WHERE c.status = 'PENDING'
   AND NOT EXISTS (
       SELECT 1
         FROM skill_ownership_conversion_item i
        WHERE i.conversion_id = c.id
          AND i.status = 'PENDING'
   );
