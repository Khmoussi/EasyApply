package com.example.EasyApply.admin;

/**
 * One row per account with its plan worked out in SQL, so the admin area can filter, sort and count every account
 * at once. Mirrors {@link com.example.EasyApply.Services.BillingService} ({@code effectivePlan},
 * {@code canUseProduct}, {@code isComplimentary}); {@code AdminIntegrationTest} checks that both agree.
 *
 * <p>Needs the named parameter {@code :now}. Computed columns:
 * <ul>
 *   <li>{@code plan}: the plan whose limits apply; {@code complimentary}: nobody pays for it</li>
 *   <li>{@code paying}: billed by Stripe; {@code set_by_hand}: a paid plan written directly in the database</li>
 *   <li>{@code access}: one of {@link Access}</li>
 *   <li>{@code attention}: one of {@link Attention}, or null</li>
 * </ul>
 */
final class AccountSql {

    /** Why the account has, or no longer has, access. */
    enum Access { PAID, PAYMENT_FAILED, COMPLIMENTARY, TRIAL, TRIAL_ENDED, CANCELED }

    /** Something an admin may want to act on, most urgent first. */
    enum Attention { PAYMENT_FAILED, LEAVING, COMPLIMENTARY_ENDING, TRIAL_ENDING }

    static final String ACCOUNTS = """
            select c.*,
                   case when c.suspended_at is not null then null
                        when c.access = 'PAYMENT_FAILED' then 'PAYMENT_FAILED'
                        when c.paying and c.cancel_at_period_end then 'LEAVING'
                        when c.grant_in_use and c.granted_until <= :now + interval '7 days' then 'COMPLIMENTARY_ENDING'
                        when c.access = 'TRIAL' and c.trial_ends_at <= :now + interval '3 days' then 'TRIAL_ENDING'
                   end as attention
            from (
                select b.*,
                       case when b.grant_in_use then b.granted_plan else b.own_plan end as plan,
                       (b.grant_in_use or b.set_by_hand) as complimentary,
                       case when b.grant_in_use or b.set_by_hand then 'COMPLIMENTARY'
                            when b.paying and b.own_status = 'PAST_DUE' then 'PAYMENT_FAILED'
                            when b.paying then 'PAID'
                            when b.own_access then 'TRIAL'
                            when b.own_plan = 'TRIAL' then 'TRIAL_ENDED'
                            else 'CANCELED'
                       end as access
                from (
                    select a.*,
                           (a.granted and (not a.own_access or a.own_plan = 'TRIAL'
                               or (a.own_plan = 'STARTER' and a.granted_plan = 'PRO'))) as grant_in_use
                    from (
                        select r.*,
                               (r.own_status in ('ACTIVE', 'PAST_DUE')
                                   or (r.own_status = 'TRIALING' and (r.trial_ends_at is null or r.trial_ends_at >= :now))) as own_access,
                               (r.stripe_subscription_id <> '' and r.own_status in ('ACTIVE', 'PAST_DUE')) as paying,
                               (r.stripe_subscription_id = '' and r.own_plan <> 'TRIAL'
                                   and r.own_status in ('ACTIVE', 'PAST_DUE')) as set_by_hand,
                               (r.granted_plan is not null
                                   and (r.granted_until is null or r.granted_until > :now)) as granted
                        from (
                            select u.id, u.google_sub, u.email, u.name, u.picture, u.created_at, u.last_seen_at,
                                   u.suspended_at, u.suspended_reason,
                                   coalesce(s.plan, 'TRIAL') as own_plan,
                                   coalesce(s.status, 'TRIALING') as own_status,
                                   coalesce(s.stripe_subscription_id, '') as stripe_subscription_id,
                                   s.stripe_customer_id, s.trial_ends_at, s.current_period_start, s.current_period_end,
                                   coalesce(s.cancel_at_period_end, false) as cancel_at_period_end,
                                   s.granted_plan, s.granted_until, s.granted_at, s.granted_by, s.grant_note
                            from app_users u
                            left join subscriptions s on s.user_id = u.id
                        ) r
                    ) a
                ) b
            ) c
            """;

    /** Same rule as {@code GmailCredentialService.isConnected}; needs an {@code accounts} row aliased {@code a}. */
    static final String GMAIL_CONNECTED = """
            exists (select 1 from oauth_credentials o
                    where o.client_registration_id = 'google' and o.principal_name = a.google_sub
                      and o.refresh_token is not null
                      and (coalesce(o.access_token_scopes, '') = '' or o.access_token_scopes like '%gmail.send%'))
            """;

    /**
     * A campaign that should be moving but isn't: its sender went silent, or it waits although nothing else of this
     * user is sending. Needs {@code campaigns} aliased {@code c} and the parameter {@code :stuckBefore}.
     */
    static final String CAMPAIGN_STUCK = """
            ((c.status = 'SENDING' and coalesce(c.heartbeat_at, c.updated_at) < :stuckBefore)
              or (c.status = 'QUEUED' and c.updated_at < :stuckBefore
                  and not exists (select 1 from campaigns s where s.user_id = c.user_id and s.status = 'SENDING')
                  and not exists (select 1 from app_users x where x.id = c.user_id and x.suspended_at is not null)))
            """;

    private AccountSql() {
    }
}
