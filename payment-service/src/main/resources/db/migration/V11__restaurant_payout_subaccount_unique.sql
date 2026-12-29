-- Step c closes a gap used by the refund-requested listener: given a payment
-- attempt's subaccount_code, reverse-look up the restaurant and the current
-- owner. The mapping is 1:1 in practice (each Paystack subaccount belongs to
-- one restaurant, created once at payout-account submission), but V3 never
-- enforced it. This index makes the invariant real so the listener can trust
-- the reverse lookup.
--
-- The column is already NOT NULL (V3), so this is a plain unique index.
CREATE UNIQUE INDEX ux_restaurant_payout_subaccount_code
    ON restaurant_payout_accounts (subaccount_code);
