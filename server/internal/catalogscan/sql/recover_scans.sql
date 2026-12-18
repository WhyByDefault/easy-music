UPDATE catalog_scans SET state='queued'
WHERE state='running' AND EXISTS(SELECT 1 FROM catalog_scan_files WHERE scan_id=catalog_scans.id);

UPDATE catalog_scans SET
    state=CASE WHEN state='canceling' THEN 'canceled' ELSE 'failed' END,
    reason=CASE WHEN state='running' THEN 'interrupted' END
WHERE state IN ('running','canceling');

DELETE FROM catalog_scan_files WHERE scan_id IN (SELECT id FROM catalog_scans WHERE state<>'queued');
DELETE FROM catalog_scan_covers WHERE scan_id IN (SELECT id FROM catalog_scans WHERE state<>'queued');
