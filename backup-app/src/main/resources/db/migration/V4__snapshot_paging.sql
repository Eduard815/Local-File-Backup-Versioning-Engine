-- Rebuilt on unlock. UTF-8 bytes keep the same ordering as Manifest.ORDER.
alter table stage_entry add column path_key varbinary(16384);
create index stage_path_order on stage_entry(job_id, path_key);
alter table snapshot_index add column manifest_hash varchar(64);
alter table entry_index add column path_key varbinary(16384);
alter table entry_index add column chunks_json clob;
create index entry_path_order on entry_index(snapshot_id, path_key);
create table issue_index (
  snapshot_id uuid not null,
  ordinal_no int not null,
  relative_path varchar(8192) not null,
  reason_code varchar(128) not null,
  safe_message varchar(512) not null,
  primary key(snapshot_id, ordinal_no)
);

-- These work tables are invisible to readers until the entire catalog has been validated.
create table pending_snapshot as select * from snapshot_index where 1=0;
create table pending_entry as select * from entry_index where 1=0;
create table pending_issue as select * from issue_index where 1=0;
