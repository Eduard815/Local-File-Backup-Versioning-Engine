create table verify_checkpoint (
  fingerprint varchar(64) primary key,
  run_id uuid unique not null
);
create table gc_live (id varchar(64) primary key);
alter table job add column attempt int default 1 not null;
alter table job add column version bigint default 0 not null;
alter table snapshot_index add column format_version int default 1;
alter table snapshot_index add column manifest_name varchar(50);
