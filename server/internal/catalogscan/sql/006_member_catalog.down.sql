-- 回退只移除可重建的读模型及其写入钩子。
DROP TABLE member_catalog_fts;
DROP TRIGGER member_remove_empty_group;
DROP TABLE member_catalog_membership;
DROP TABLE member_catalog_groups;
DROP TABLE member_catalog_tracks;
DROP TRIGGER member_override_update;
DROP TRIGGER member_override_insert;
DROP TRIGGER member_copy_delete;
DROP TRIGGER member_copy_update;
DROP TRIGGER member_copy_insert;
DROP TABLE member_catalog_pending;
DROP TABLE member_catalog_revision;
