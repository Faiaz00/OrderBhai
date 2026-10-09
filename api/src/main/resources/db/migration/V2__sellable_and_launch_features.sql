create table product_variants (
    id uuid primary key default gen_random_uuid(),
    shop_id uuid not null references shops(id),
    product_id uuid not null references products(id),
    size varchar(60),
    color varchar(60),
    sku varchar(80),
    stock integer not null check (stock >= 0),
    created_at timestamptz not null default now(),
    unique (product_id, size, color),
    unique (shop_id, sku)
);
create index product_variants_shop_idx on product_variants(shop_id, product_id);

alter table order_items add column variant_id uuid references product_variants(id);
create index order_items_variant_idx on order_items(variant_id);

create table shop_invites (
    id uuid primary key default gen_random_uuid(),
    shop_id uuid not null references shops(id),
    email varchar(320) not null,
    role varchar(20) not null check (role = 'STAFF'),
    token_hash varchar(64) not null unique,
    invited_by uuid not null references users(id),
    expires_at timestamptz not null,
    accepted_at timestamptz,
    created_at timestamptz not null default now()
);

create table ad_spend (
    id uuid primary key default gen_random_uuid(),
    shop_id uuid not null references shops(id),
    amount_paisa bigint not null check (amount_paisa >= 0),
    spent_on date not null,
    platform varchar(80) not null,
    notes varchar(1000),
    created_by uuid references users(id),
    created_at timestamptz not null default now()
);
create index ad_spend_shop_date_idx on ad_spend(shop_id, spent_on);

alter table customers add column notes text;
alter table customers add column blocked boolean not null default false;
alter table customers add column shared_risk_opt_out boolean not null default false;

create table plans (
    code varchar(40) primary key,
    name varchar(100) not null,
    monthly_order_limit integer,
    monthly_price_paisa bigint not null default 0 check (monthly_price_paisa >= 0),
    seat_limit integer,
    active boolean not null default true
);
insert into plans(code, name, monthly_order_limit, monthly_price_paisa, seat_limit) values
    ('FREE', 'Free', 30, 0, 1),
    ('GROWTH', 'Growth', 1000, 0, 5),
    ('PRO', 'Pro', null, 0, 20);

create table subscriptions (
    id uuid primary key default gen_random_uuid(),
    shop_id uuid not null references shops(id),
    plan_code varchar(40) not null references plans(code),
    status varchar(20) not null check (status in ('ACTIVE', 'PAST_DUE', 'CANCELLED', 'EXPIRED')),
    starts_at timestamptz not null default now(),
    renews_at timestamptz,
    grace_until timestamptz,
    activated_by uuid references users(id),
    created_at timestamptz not null default now()
);
create unique index subscriptions_one_active_per_shop on subscriptions(shop_id) where status = 'ACTIVE';

create table payment_records (
    id uuid primary key default gen_random_uuid(),
    shop_id uuid not null references shops(id),
    subscription_id uuid references subscriptions(id),
    gateway varchar(30) not null,
    amount_paisa bigint not null check (amount_paisa > 0),
    status varchar(20) not null check (status in ('PENDING', 'PAID', 'FAILED', 'CANCELLED')),
    reference varchar(200),
    gateway_transaction_id varchar(200),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    unique(gateway, gateway_transaction_id)
);

create table platform_admins (
    user_id uuid primary key references users(id),
    created_at timestamptz not null default now()
);

create table audit_logs (
    id uuid primary key default gen_random_uuid(),
    shop_id uuid references shops(id),
    actor_user_id uuid references users(id),
    action varchar(80) not null,
    entity_type varchar(80) not null,
    entity_id uuid,
    details jsonb not null default '{}'::jsonb,
    created_at timestamptz not null default now()
);
create index audit_logs_shop_created_idx on audit_logs(shop_id, created_at desc);

create table notification_log (
    id uuid primary key default gen_random_uuid(),
    shop_id uuid references shops(id),
    recipient varchar(320) not null,
    notification_type varchar(60) not null,
    sent_at timestamptz not null default now()
);
create index notification_log_type_date_idx on notification_log(notification_type, sent_at);

create table shop_settings (
    shop_id uuid primary key references shops(id),
    shared_risk_enabled boolean not null default true,
    daily_summary_enabled boolean not null default true,
    courier_provider varchar(80),
    updated_at timestamptz not null default now()
);

create table shared_risk_outcomes (
    id uuid primary key default gen_random_uuid(),
    shop_id uuid not null references shops(id),
    order_id uuid not null references orders(id),
    phone_hash varchar(128) not null,
    outcome varchar(20) not null check (outcome in ('DELIVERED', 'RETURNED')),
    outcome_date date not null,
    created_at timestamptz not null default now(),
    unique(order_id, outcome)
);
create index shared_risk_hash_date_idx on shared_risk_outcomes(phone_hash, outcome_date desc);

create table renewal_reminders (
    id uuid primary key default gen_random_uuid(),
    subscription_id uuid not null references subscriptions(id),
    reminder_type varchar(40) not null,
    sent_at timestamptz not null default now(),
    unique(subscription_id, reminder_type)
);

create table courier_integrations (
    id uuid primary key default gen_random_uuid(),
    shop_id uuid not null references shops(id),
    provider varchar(80) not null,
    enabled boolean not null default false,
    configuration jsonb not null default '{}'::jsonb,
    created_at timestamptz not null default now(),
    unique(shop_id, provider)
);

create table feedback_items (
    id uuid primary key default gen_random_uuid(),
    shop_id uuid not null references shops(id),
    category varchar(80) not null,
    description text not null,
    status varchar(20) not null default 'OPEN' check (status in ('OPEN', 'REVIEWING', 'PLANNED', 'DONE', 'DECLINED')),
    created_at timestamptz not null default now()
);

create or replace function write_order_audit() returns trigger language plpgsql as $$
begin
    if TG_OP = 'UPDATE' and old.status is distinct from new.status then
        insert into audit_logs(shop_id, action, entity_type, entity_id, details)
        values (new.shop_id, 'ORDER_STATUS_CHANGED', 'ORDER', new.id,
                jsonb_build_object('from', old.status, 'to', new.status));
    end if;
    return new;
end;
$$;
create trigger orders_status_audit after update of status on orders
    for each row execute function write_order_audit();

create or replace function write_product_delete_audit() returns trigger language plpgsql as $$
begin
    if old.deleted_at is null and new.deleted_at is not null then
        insert into audit_logs(shop_id, action, entity_type, entity_id, details)
        values (new.shop_id, 'PRODUCT_DELETED', 'PRODUCT', new.id, jsonb_build_object('name', old.name));
    end if;
    return new;
end;
$$;
create trigger products_delete_audit after update of deleted_at on products
    for each row execute function write_product_delete_audit();

create or replace function write_plan_audit() returns trigger language plpgsql as $$
begin
    insert into audit_logs(shop_id, action, entity_type, entity_id, details)
    values (new.shop_id, 'PLAN_CHANGED', 'SUBSCRIPTION', new.id,
            jsonb_build_object('plan', new.plan_code, 'status', new.status));
    return new;
end;
$$;
create trigger subscriptions_audit after insert on subscriptions
    for each row execute function write_plan_audit();
