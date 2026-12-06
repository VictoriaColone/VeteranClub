-- Remove the extra wait for existing, confirmed WeChat direct payments.
-- After-sales flags, income amounts and withdrawal allocations remain in place.
UPDATE wallet_income w
SET release_at = (SELECT o.finished_at FROM club_order o WHERE o.id = w.order_id)
WHERE w.fund_mode = 'real'
  AND EXISTS (
      SELECT 1 FROM club_order o
      JOIN payment_attempt p
        ON p.id = o.payment_id AND p.order_id = o.id AND p.user_id = o.boss_id AND p.amount = o.amount
      JOIN income_entry i ON i.order_id = o.id
      WHERE o.id = w.order_id AND o.status = 'completed'
        AND i.id = w.income_id AND i.player_id = w.player_id AND i.amount = w.amount
        AND o.paid_at IS NOT NULL AND o.finished_at >= o.paid_at AND o.finished_at < w.release_at
        AND p.channel IN ('wechat', 'wechat_h5', 'wechat_native') AND p.status = 'paid' AND p.currency = 'CNY'
        AND TRIM(p.merchant_id) <> '' AND TRIM(p.transaction_id) <> ''
        AND EXISTS (
            SELECT 1 FROM payment_notification n WHERE n.payment_id = p.id
              AND LEFT(n.event_key, CHAR_LENGTH(p.channel) + 1) = CONCAT(p.channel, ':')
        )
  );
