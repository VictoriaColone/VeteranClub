-- Remove the extra T+3 platform hold on WeChat virtual payment income;
-- income becomes withdrawable as soon as WeChat settlement is verified.
UPDATE wallet_income w
SET release_at = (SELECT o.finished_at FROM club_order o WHERE o.id = w.order_id)
WHERE (w.fund_mode = 'virtual_pending'
    OR (w.fund_mode = 'real' AND EXISTS (
        SELECT 1 FROM wechat_virtual_settlement_allocation a WHERE a.order_id = w.order_id
    )))
  AND EXISTS (
      SELECT 1 FROM club_order o
      WHERE o.id = w.order_id AND o.finished_at IS NOT NULL AND o.finished_at < w.release_at
  );
