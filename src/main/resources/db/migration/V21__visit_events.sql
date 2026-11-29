-- Anonymous page-section visits for the admin dashboard. visitor_id is a random id kept in the browser; no IP or full URL is stored.
create table visit_events (
    id binary(16) not null primary key,
    visitor_id varchar(36) not null,
    user_id binary(16) null,
    section varchar(61) not null,
    occurred_at timestamp(6) not null,
    constraint fk_visit_user foreign key (user_id) references app_users(id) on delete set null
);
create index ix_visit_events_time on visit_events(occurred_at);
create index ix_visit_events_user on visit_events(user_id, occurred_at);
