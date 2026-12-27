-- Rebuildable read index. The signed-off rows_json stays the source of evidence.
-- Existing previews have no cached summary. They use the same indexed live counts.
ALTER TABLE impact_preview ADD COLUMN static_stats JSON;
CREATE TABLE preview_entry (
  tenant_id BIGINT NOT NULL,
  preview_id BIGINT NOT NULL,
  line_no INT NOT NULL,
  member_id BIGINT NOT NULL,
  department_id BIGINT NOT NULL,
  device_id BIGINT NOT NULL,
  language VARCHAR(16),
  decision VARCHAR(16) NOT NULL,
  requires_sign BOOLEAN NOT NULL,
  has_gap BOOLEAN NOT NULL,
  retiring BOOLEAN NOT NULL,
  PRIMARY KEY (tenant_id,preview_id,line_no),
  KEY ix_entry_person (tenant_id,preview_id,member_id),
  FOREIGN KEY (tenant_id,preview_id) REFERENCES impact_preview(tenant_id,id)
);
INSERT INTO preview_entry(tenant_id,preview_id,line_no,member_id,department_id,device_id,language,
                          decision,requires_sign,has_gap,retiring)
SELECT p.tenant_id,p.id,j.line_no,j.mid,j.dept,COALESCE(j.device,0),j.lang,j.decision,
       COALESCE(j.must_sign,0),COALESCE(j.has_gap,0),j.retiring
FROM impact_preview p JOIN JSON_TABLE(p.rows_json,'$[*]' COLUMNS(
  line_no FOR ORDINALITY, mid BIGINT PATH '$.memberId', dept BIGINT PATH '$.departmentId',
  device BIGINT PATH '$.deviceId', lang VARCHAR(16) PATH '$.language',
  decision VARCHAR(16) PATH '$.result', must_sign TINYINT PATH '$.required',
  has_gap TINYINT PATH '$.gap', retiring TINYINT EXISTS PATH '$.retiring[0]'
)) j;
