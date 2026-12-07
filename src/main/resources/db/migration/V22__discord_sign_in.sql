-- Discord sign-in for the Discord Activity: the verified Discord user ID of a linked account.
alter table app_users add column discord_id varchar(20) null;
create unique index ux_app_users_discord_id on app_users (discord_id);
