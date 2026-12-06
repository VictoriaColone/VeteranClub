-- Apply the confirmation-based 72-hour deadline without changing booked amounts,
-- settlement classifications or any existing withdrawal allocations.
UPDATE wallet_income w
SET release_at = (SELECT o.finished_at + 259200000 FROM club_order o WHERE o.id = w.order_id)
WHERE w.fund_mode IN ('virtual_pending', 'real')
  AND EXISTS (
      SELECT 1 FROM club_order o
      JOIN payment_attempt p
        ON p.id = o.payment_id AND p.order_id = o.id AND p.user_id = o.boss_id AND p.amount = o.amount
      JOIN wechat_virtual_payment_context c ON c.payment_id = p.id AND c.offer_id = p.merchant_id
      WHERE o.id = w.order_id AND o.status = 'completed' AND o.paid_at IS NOT NULL AND o.finished_at IS NOT NULL
        AND p.channel = 'wechat_virtual' AND p.status = 'paid' AND p.currency = 'CNY'
        AND p.amount > 0 AND MOD(p.amount, 100) = 0 AND p.transaction_id = CONCAT('xpay:', p.id)
        AND (w.fund_mode = 'virtual_pending'
             OR EXISTS (SELECT 1 FROM wechat_virtual_settlement_allocation a WHERE a.order_id = o.id))
  );
