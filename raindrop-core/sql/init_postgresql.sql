CREATE TABLE IF NOT EXISTS "soc_raindrop_worker" (
    "id"             bigint                   NOT NULL,
    "code"           varchar(128)             NOT NULL DEFAULT '',
    "time_unit"      smallint                 NOT NULL DEFAULT 2,
    "heartbeat_time" TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "create_time"    TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "update_time"    TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    "version"        bigint                   NOT NULL DEFAULT 1,
    "del_flag"       smallint                 NOT NULL DEFAULT 2,
    CONSTRAINT "PK_soc_raindrop_worker" PRIMARY KEY ("id")
);

CREATE INDEX IF NOT EXISTS "idx_soc_raindrop_worker_hb_time" ON "soc_raindrop_worker" ("heartbeat_time");
CREATE INDEX IF NOT EXISTS "idx_soc_raindrop_worker_code" ON "soc_raindrop_worker" ("code");

INSERT INTO "soc_raindrop_worker"("id", "heartbeat_time")
VALUES (1, '2023-01-01 00:00:00'),
       (2, '2023-01-01 00:00:00'),
       (3, '2023-01-01 00:00:00'),
       (4, '2023-01-01 00:00:00'),
       (5, '2023-01-01 00:00:00'),
       (6, '2023-01-01 00:00:00')
ON CONFLICT ("id") DO NOTHING;
