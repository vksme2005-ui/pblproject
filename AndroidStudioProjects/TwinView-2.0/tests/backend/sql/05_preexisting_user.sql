-- Simulates an account registered BEFORE the migrations were applied (the situation in the
-- live TwinView 2.0 project): it has no profile until 20261208000900_backfill_profiles.sql runs.
insert into auth.users (id, email, raw_user_meta_data)
values ('33333333-3333-3333-3333-333333333333', 'early@example.com', '{"full_name":"Early Adopter"}');
