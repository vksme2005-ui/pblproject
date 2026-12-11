-- Reference data. Safe to re-run. User data is never seeded here; create demo data
-- through the app or scripts/seed_demo_data.sql against a local stack.
insert into public.asset_categories (slug, label, sort_order) values
  ('cnc_machine',      'CNC machine',            10),
  ('lathe',            'Lathe',                  20),
  ('milling_machine',  'Milling machine',        30),
  ('pump',             'Pump',                   40),
  ('compressor',       'Compressor',             50),
  ('motor',            'Electric motor',         60),
  ('conveyor',         'Conveyor',               70),
  ('generator',        'Generator',              80),
  ('hvac',             'HVAC unit',              90),
  ('robot',            'Industrial robot',      100),
  ('press',            'Press',                 110),
  ('boiler',           'Boiler',                120),
  ('other',            'Other',                 999)
on conflict (slug) do update set label = excluded.label, sort_order = excluded.sort_order;
