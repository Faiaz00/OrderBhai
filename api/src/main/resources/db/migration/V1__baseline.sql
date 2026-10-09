create extension if not exists pgcrypto;

create table users (
    id uuid primary key default gen_random_uuid(),
    firebase_uid varchar(128) not null unique,
    email varchar(320),
    display_name varchar(200),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

create table shops (
    id uuid primary key default gen_random_uuid(),
    name varchar(160) not null,
    created_at timestamptz not null default now(),
    deleted_at timestamptz
);

create table shop_members (
    shop_id uuid not null references shops(id),
    user_id uuid not null references users(id),
    role varchar(20) not null check (role in ('OWNER', 'STAFF')),
    created_at timestamptz not null default now(),
    primary key (shop_id, user_id)
);

create table products (
    id uuid primary key default gen_random_uuid(),
    shop_id uuid not null references shops(id),
    name varchar(200) not null,
    sku varchar(80),
    selling_price_paisa bigint not null check (selling_price_paisa >= 0),
    cost_price_paisa bigint not null check (cost_price_paisa >= 0),
    stock integer not null check (stock >= 0),
    low_stock_threshold integer not null default 0 check (low_stock_threshold >= 0),
    photo_url text,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    deleted_at timestamptz,
    unique(shop_id, sku)
);
create index products_shop_live_idx on products(shop_id, created_at desc) where deleted_at is null;

create table customers (
    id uuid primary key default gen_random_uuid(),
    shop_id uuid not null references shops(id),
    name varchar(200) not null,
    phone varchar(20) not null,
    address text,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    unique(shop_id, phone)
);

create table orders (
    id uuid primary key default gen_random_uuid(),
    shop_id uuid not null references shops(id),
    customer_id uuid not null references customers(id),
    status varchar(20) not null default 'PENDING'
        check (status in ('PENDING', 'CONFIRMED', 'SHIPPED', 'DELIVERED', 'RETURNED', 'CANCELLED')),
    subtotal_paisa bigint not null check (subtotal_paisa >= 0),
    discount_paisa bigint not null default 0 check (discount_paisa >= 0),
    delivery_charge_paisa bigint not null default 0 check (delivery_charge_paisa >= 0),
    delivery_cost_paisa bigint not null default 0 check (delivery_cost_paisa >= 0),
    return_shipping_paisa bigint not null default 0 check (return_shipping_paisa >= 0),
    payment_method varchar(40) not null default 'CASH_ON_DELIVERY',
    courier_name varchar(120),
    tracking_number varchar(120),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);
create index orders_shop_created_idx on orders(shop_id, created_at desc);
create index orders_shop_status_idx on orders(shop_id, status);

create table order_items (
    id uuid primary key default gen_random_uuid(),
    order_id uuid not null references orders(id) on delete cascade,
    product_id uuid references products(id),
    product_name varchar(200) not null,
    quantity integer not null check (quantity > 0),
    unit_price_paisa bigint not null check (unit_price_paisa >= 0),
    cost_price_paisa bigint not null check (cost_price_paisa >= 0)
);

create table order_status_history (
    id uuid primary key default gen_random_uuid(),
    order_id uuid not null references orders(id) on delete cascade,
    old_status varchar(20),
    new_status varchar(20) not null,
    changed_by uuid references users(id),
    changed_at timestamptz not null default now()
);
create index order_history_order_idx on order_status_history(order_id, changed_at);

create table ai_usage (
    id uuid primary key default gen_random_uuid(),
    shop_id uuid not null references shops(id),
    requested_at timestamptz not null default now()
);
create index ai_usage_shop_month_idx on ai_usage(shop_id, requested_at);
