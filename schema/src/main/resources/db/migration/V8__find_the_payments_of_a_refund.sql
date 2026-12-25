-- For the receipt of a refund. Without this index PostgreSQL went through all payments of the merchant for it, and every
-- till of the merchant waited meanwhile. It took a year of sales to notice, see docs/performance.md.
--
-- No sale can be stored while the index is built, which takes about a second for each million payments. The tills hand
-- them over a little later, so this is simpler than CREATE INDEX CONCURRENTLY, which can stop half way.
CREATE INDEX tenders_by_refund ON tenders (merchant_id, refund_id) WHERE refund_id IS NOT NULL;
