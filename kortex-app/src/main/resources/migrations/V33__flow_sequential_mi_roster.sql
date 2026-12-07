-- Only new sequential MI activations have an authoritative remaining roster.
ALTER TABLE kx_flow_activity_inst ADD COLUMN mi_remaining_assignees jsonb;
