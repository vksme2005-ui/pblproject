-- AI assistant conversations, messages and usage tracking.
-- Messages and usage rows are written ONLY by Edge Functions using the service role
-- (after verifying the caller's JWT). Clients can read their own rows.

create table public.ai_conversations (
  id          uuid primary key default gen_random_uuid(),
  owner_id    uuid not null default auth.uid() references auth.users (id) on delete cascade,
  asset_id    uuid references public.assets (id) on delete set null,
  title       text not null default 'New conversation' check (char_length(title) <= 160),
  archived    boolean not null default false,
  created_at  timestamptz not null default now(),
  updated_at  timestamptz not null default now()
);

create index ai_conversations_owner_idx on public.ai_conversations (owner_id, updated_at desc);

create trigger ai_conversations_set_updated_at
  before update on public.ai_conversations
  for each row execute function public.set_updated_at();

alter table public.ai_conversations enable row level security;

create policy "ai_conversations: owner can read"
  on public.ai_conversations for select to authenticated
  using (owner_id = (select auth.uid()));

create policy "ai_conversations: owner can insert"
  on public.ai_conversations for insert to authenticated
  with check (
    owner_id = (select auth.uid())
    and (asset_id is null or public.owns_asset(asset_id))
  );

create policy "ai_conversations: owner can update"
  on public.ai_conversations for update to authenticated
  using (owner_id = (select auth.uid()))
  with check (
    owner_id = (select auth.uid())
    and (asset_id is null or public.owns_asset(asset_id))
  );

create policy "ai_conversations: owner can delete"
  on public.ai_conversations for delete to authenticated
  using (owner_id = (select auth.uid()));

create table public.ai_messages (
  id                 uuid primary key default gen_random_uuid(),
  conversation_id    uuid not null references public.ai_conversations (id) on delete cascade,
  owner_id           uuid not null references auth.users (id) on delete cascade,
  role               public.ai_message_role not null,
  content            text not null check (char_length(content) <= 32000),
  provider           public.ai_provider,
  model              text,
  prompt_tokens      int check (prompt_tokens >= 0),
  completion_tokens  int check (completion_tokens >= 0),
  created_at         timestamptz not null default now()
);

create index ai_messages_conversation_idx on public.ai_messages (conversation_id, created_at);

alter table public.ai_messages enable row level security;

create policy "ai_messages: owner can read"
  on public.ai_messages for select to authenticated
  using (owner_id = (select auth.uid()));

-- No insert/update/delete policies for clients: written by Edge Functions only.

create table public.ai_usage (
  id                 uuid primary key default gen_random_uuid(),
  owner_id           uuid not null references auth.users (id) on delete cascade,
  conversation_id    uuid references public.ai_conversations (id) on delete set null,
  feature            text not null default 'chat' check (feature in ('chat', 'inspection_summary', 'report')),
  provider           public.ai_provider not null,
  model              text not null,
  prompt_tokens      int not null default 0 check (prompt_tokens >= 0),
  completion_tokens  int not null default 0 check (completion_tokens >= 0),
  total_tokens       int generated always as (prompt_tokens + completion_tokens) stored,
  latency_ms         int check (latency_ms >= 0),
  success            boolean not null,
  error_code         text,
  created_at         timestamptz not null default now()
);

create index ai_usage_owner_date_idx on public.ai_usage (owner_id, created_at desc);

alter table public.ai_usage enable row level security;

create policy "ai_usage: owner can read"
  on public.ai_usage for select to authenticated
  using (owner_id = (select auth.uid()));

revoke insert, update, delete on public.ai_messages, public.ai_usage from anon, authenticated;
