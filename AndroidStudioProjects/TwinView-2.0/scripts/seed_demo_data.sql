-- Optional demo data for a LOCAL stack. Sign up in the app first, then run in Studio's SQL editor
-- (as postgres) after replacing the email below. Never run against production.
do $$
declare uid uuid; a1 uuid; a2 uuid;
begin
  select id into uid from auth.users where email = 'demo@example.com';
  if uid is null then raise exception 'Sign up demo@example.com in the app first'; end if;
  insert into public.assets (owner_id, name, category, manufacturer, model_number, serial_number, location, installation_date, status, criticality, specifications)
  values (uid, 'CNC Mill 1', 'cnc_machine', 'Haas', 'VF-2', 'HAAS-VF2-0001', 'Bay 3', '2022-05-10', 'active', 'high', '{"Spindle speed":"8100 rpm","Power":"22.4 kW"}')
  returning id into a1;
  insert into public.assets (owner_id, name, category, manufacturer, model_number, serial_number, location, status, criticality)
  values (uid, 'Coolant Pump 7', 'pump', 'Grundfos', 'CR 5-10', 'GF-CR5-7781', 'Bay 3', 'faulty', 'medium')
  returning id into a2;
  insert into public.inspections (owner_id, asset_id, condition, inspector_name, checklist, notes)
  values (uid, a2, 'poor', 'Demo Technician', '[{"item":"No leaks (oil, coolant, air)","ok":false}]', 'Coolant seepage at mechanical seal.');
  insert into public.maintenance_records (owner_id, asset_id, title, maintenance_type, status, performed_on, next_due_on, technician, cost)
  values (uid, a1, 'Spindle lubrication', 'preventive', 'completed', current_date - 30, current_date + 60, 'Demo Technician', 1500);
end $$;
