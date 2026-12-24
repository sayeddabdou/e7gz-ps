package ps.e7gz.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import org.junit.jupiter.api.Test;
import ps.e7gz.support.RepoFiles;

/**
 * The migrations are exact copies of the physical model (CLAUDE.md §5: never edit V1__baseline.sql).
 * If the model in docs/04-erd/physical changes, the change goes in a NEW migration, and this test tells you.
 */
class MigrationFilesTest {

    @Test
    void baselineIsTheUnchangedPhysicalModelExport() throws IOException {
        assertThat(classpath("db/migration/V1__baseline.sql"))
                .isEqualTo(docs("V1__e7gz_ps_baseline_v1_1_27.sql"));
    }

    @Test
    void securityBaselineIsTheDocumentedOneWithOnlyAHeaderAdded() throws IOException {
        assertThat(classpath("db/migration/R__security_baseline.sql"))
                .contains("${flyway:timestamp}")
                .endsWith(docs("E7GZ-PS-security-baseline-v1.1.27.sql"));
    }

    /** v1.1.28 (E7-12): the guard-identifier migration is the model's own block, byte for byte. */
    @Test
    void guardIdentifierMigrationIsTheModelsV1128Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_28_guard_error_identifiers\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.28 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        assertThat(classpath("db/migration/V202609291200__guard_error_identifiers.sql")).isEqualTo(block);
    }

    /** v1.1.29 (E7-23): the abuse-alert trigger runs as its owner; the model's own block, byte for byte. */
    @Test
    void adminAlertTriggerMigrationIsTheModelsV1129Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_29_admin_alert_trigger_security_definer\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.29 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        assertThat(classpath("db/migration/V202610021800__admin_alert_trigger_security_definer.sql")).isEqualTo(block);
    }

    /** v1.1.30 (E7-23): what the migration adds is modelled in the .dbm under the same names. */
    @Test
    void venueCreatedAtAndUniqueAreaNamesAreInTheModel() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String migration = classpath("db/migration/V202610022000__venue_created_at_area_name_unique.sql");
        String venueTable = model.substring(model.indexOf("<table name=\"venue\" layers"),
                model.indexOf("</table>", model.indexOf("<table name=\"venue\" layers")));

        assertThat(venueTable).contains("<column name=\"created_at\" not-null=\"true\" default-value=\"clock_timestamp()\">");
        assertThat(model).contains("<index name=\"ix_venue_created_at\" table=\"venue.venue\"")
                .contains("<index name=\"ux_area_name_normalized\" table=\"geo.area\"");
        assertThat(migration).contains("ADD COLUMN created_at timestamp with time zone NOT NULL DEFAULT clock_timestamp()")
                .contains("CREATE INDEX ix_venue_created_at ON venue.venue USING btree (created_at, id)")
                .contains("CREATE UNIQUE INDEX ux_area_name_normalized ON geo.area USING btree (lower(btrim(name)))");
    }

    /** v1.1.31 (E7-23 PR 3, PCR-005): the photo life-cycle columns, check and index are modelled under the same names. */
    @Test
    void venueImageLifeCycleIsInTheModel() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String migration = classpath("db/migration/V202610031200__venue_image_upload_and_removal.sql");
        int start = model.indexOf("<table name=\"venue_image\" layers");
        String table = model.substring(start, model.indexOf("</table>", start));

        for (String column : new String[] {"uploaded_at", "processed_at", "removed_at"}) {
            assertThat(table).contains("<column name=\"" + column + "\">");
            assertThat(migration).contains("ADD COLUMN " + column + " timestamp with time zone");
        }
        assertThat(table).contains("<column name=\"created_at\" not-null=\"true\" default-value=\"clock_timestamp()\">")
                .contains("<constraint name=\"ck_venue_image_life_cycle\"")
                .contains("(processed_at IS NULL OR uploaded_at IS NOT NULL) AND (uploaded_at IS NULL OR sort_order IS NOT NULL)");
        assertThat(model).contains("<index name=\"ix_venue_image_visible\" table=\"venue.venue_image\"")
                .contains("<predicate> <![CDATA[uploaded_at IS NOT NULL AND removed_at IS NULL]]> </predicate>");
        assertThat(migration)
                .contains("ADD COLUMN created_at timestamp with time zone NOT NULL DEFAULT clock_timestamp()")
                .contains("CHECK ((processed_at IS NULL OR uploaded_at IS NOT NULL) AND (uploaded_at IS NULL OR sort_order IS NOT NULL))")
                .contains("CREATE INDEX ix_venue_image_visible ON venue.venue_image USING btree (venue_id, sort_order)")
                .contains("WHERE uploaded_at IS NOT NULL AND removed_at IS NULL");
    }

    /**
     * v1.1.32 (E7-30): the Emergency selling-block guard fix is the model's own block, byte for byte, and every
     * table-specific field access (the Emergency scope check and the subject-immutability checks) sits inside its own
     * table's TG_TABLE_SCHEMA test.
     */
    @Test
    void emergencySellingBlockGuardFixIsTheModelsV1132Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_32_emergency_selling_block_guard_fix\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.32 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        String migration = classpath("db/migration/V202610031800__fix_emergency_selling_block_guard.sql");

        assertThat(migration).isEqualTo(block);
        String body = migration.substring(migration.indexOf("CREATE OR REPLACE FUNCTION operations.guard_emergency_selling_block()"));
        assertThat(body)
                .contains("IF TG_TABLE_SCHEMA = 'venue' THEN\n"
                        + "            IF v_scope <> 'VENUE' OR NEW.venue_id IS DISTINCT FROM v_venue THEN")
                .contains("IF TG_TABLE_SCHEMA = 'resource' THEN\n"
                        + "            IF v_scope <> 'RESOURCE' OR NEW.resource_id IS DISTINCT FROM v_resource THEN")
                .doesNotContain("ELSE\n            IF v_scope <> 'RESOURCE'")
                .contains("IF TG_TABLE_SCHEMA = 'venue' THEN\n                IF NEW.venue_id IS DISTINCT FROM OLD.venue_id THEN")
                .contains("IF TG_TABLE_SCHEMA = 'resource' THEN\n                IF NEW.resource_id IS DISTINCT FROM OLD.resource_id THEN")
                .doesNotContain("TG_TABLE_SCHEMA = 'venue' AND")
                .doesNotContain("TG_TABLE_SCHEMA = 'resource' AND")
                .doesNotContain("CREATE TRIGGER")
                .doesNotContain("DROP ");
    }

    /**
     * v1.1.33 (E7-40): the column and table comment are modelled on {@code technical.scheduled_job}, and the migration
     * ends with the model's own function block, byte for byte: job_finish takes SUPERSEDED, a later due time and a next
     * run (attempt back to 0), and the guard lets due_at and attempt change that way only inside job_finish.
     */
    @Test
    void scheduledJobFinishAndCorrelationIsTheModelsV1133Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String migration = classpath("db/migration/V202610091200__scheduled_job_finish_and_correlation.sql");
        int tableStart = model.indexOf("<table name=\"scheduled_job\" layers");
        String table = model.substring(tableStart, model.indexOf("</table>", tableStart));
        String open = "<genericsql name=\"v1_1_33_scheduled_job_finish_and_correlation\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.33 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));

        assertThat(table).contains("<column name=\"correlation_id\" not-null=\"true\">\n\t\t<type name=\"uuid\"")
                .contains("type/subject/idempotency_key/correlation_id are immutable; due_at moves only through "
                        + "job_rearm or job_finish.");
        assertThat(migration).contains("ADD COLUMN correlation_id uuid;")
                .contains("UPDATE technical.scheduled_job SET correlation_id = id WHERE correlation_id IS NULL;")
                .contains("ALTER COLUMN correlation_id SET NOT NULL;")
                .contains("type/subject/idempotency_key/correlation_id are immutable; due_at moves only through "
                        + "job_rearm or job_finish.")
                .endsWith(block);
        for (String trigger : new String[] {"tr_125_scheduled_job_guard", "tr_guard_tournament_scheduled_job",
                "tr_tournament_job_final_state"}) {
            assertThat(migration).contains("DISABLE TRIGGER " + trigger + ";").contains("ENABLE TRIGGER " + trigger + ";");
        }
        assertThat(block).contains("DROP FUNCTION technical.job_finish(uuid,text,text,text);")
                .contains("p_status NOT IN ('DONE','SUPERSEDED','FAILED','PENDING')")
                .contains("technical.has_write('technical.scheduled_job',OLD.id::text)")
                .contains("attempt=CASE WHEN p_next_run THEN 0 ELSE j.attempt END")
                .contains("NEW.attempt=0 AND NEW.status='PENDING' AND OLD.status='LEASED'")
                .contains("REVOKE ALL ON FUNCTION technical.job_finish(uuid,text,text,text,timestamptz,boolean) FROM PUBLIC;");
    }

    /**
     * v1.1.34 (E7-48, PCR-007): the migration is the model's own block, byte for byte; the guard is the V1 definition
     * with exactly one line added (ACTIVE -> CANCELLED / VENUE_CANCELLED_MANUAL_BOOKING for MANUAL only), and the
     * commit-time provenance check is a deferred constraint trigger. No other object is touched.
     */
    @Test
    void manualActiveCancelMigrationIsTheModelsV1134Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_34_manual_booking_active_cancel\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.34 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        String migration = classpath("db/migration/V202610102240__manual_booking_active_cancel.sql");
        assertThat(migration).isEqualTo(block);

        String guardOpen = "CREATE OR REPLACE FUNCTION booking.guard_booking_transition()";
        String baselineGuard = function(classpath("db/migration/V1__baseline.sql"), guardOpen);
        String migratedGuard = function(migration, guardOpen);
        String added = "    OR (NEW.source='MANUAL' AND r='VENUE_CANCELLED_MANUAL_BOOKING')"
                + "  -- PCR-007; actor checked at commit (below)\n";
        assertThat(migratedGuard.replace(added, "")).as("the guard is V1's, plus one line").isEqualTo(baselineGuard);
        assertThat(migratedGuard).containsOnlyOnce(added);

        assertThat(migration).contains("verifies the RECORDED actor provenance, not an independently authenticated");
        String sql = migration.substring(migration.indexOf(guardOpen));
        assertThat(sql)
                .contains("CREATE CONSTRAINT TRIGGER tr_booking_manual_active_cancel_provenance\n"
                        + "AFTER UPDATE OF status ON booking.booking\nDEFERRABLE INITIALLY DEFERRED")
                .contains("REVOKE ALL ON FUNCTION booking.assert_manual_active_cancel_provenance() FROM PUBLIC;")
                .doesNotContain("tr_03_booking_transition_guard")
                .doesNotContain("begin_command")
                .doesNotContain("ALTER TABLE")
                .doesNotContain("set_config");
    }

    /**
     * v1.1.35 (E7-58 D1): the migration is the model's own block, byte for byte; ex_customer_no_overlap keeps its name,
     * columns, operators and method, and only its predicate gains the AWAITING exemption. No other object is touched.
     */
    @Test
    void lateConfirmAwaitingOverlapMigrationIsTheModelsV1135Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_35_late_confirm_awaiting_overlap\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.35 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        String migration = classpath("db/migration/V202610131300__late_confirm_awaiting_overlap.sql");
        assertThat(migration).isEqualTo(block);

        String baseline = classpath("db/migration/V1__baseline.sql");
        String exclusion = "    EXCLUDE USING gist (\n        customer_id WITH =,\n        commitment_period WITH &&\n    )\n";
        assertThat(baseline).containsOnlyOnce("ADD CONSTRAINT ex_customer_no_overlap\n" + exclusion
                + "    WHERE (commitment_period IS NOT NULL);");
        String sql = migration.substring(migration.indexOf("ALTER TABLE booking.booking"));
        assertThat(sql)
                .startsWith("ALTER TABLE booking.booking\n    DROP CONSTRAINT ex_customer_no_overlap;\n")
                .containsOnlyOnce("ADD CONSTRAINT ex_customer_no_overlap\n" + exclusion
                        + "    WHERE (commitment_period IS NOT NULL AND status <> 'AWAITING_CUSTOMER_CONFIRMATION');")
                .containsOnlyOnce("DROP ")
                .doesNotContain("FUNCTION")
                .doesNotContain("TRIGGER")
                .doesNotContain("derive_commitment_period")
                .doesNotContain("ck_booking_commitment_period_shape")
                .doesNotContain("UPDATE ")
                .doesNotContain("GRANT");
    }

    /**
     * v1.1.36 (E7-56): the migration is the model's own block, byte for byte; it adds the one SECURITY DEFINER producer
     * of Admin Alerts with a fixed search_path and changes no table, trigger or grant (the security baseline grants
     * EXECUTE; e7gz_app_runtime keeps no INSERT or UPDATE on admin.admin_alert).
     */
    @Test
    void adminRaiseAlertMigrationIsTheModelsV1136Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_36_admin_raise_alert\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.36 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        String migration = classpath("db/migration/V202610150400__admin_raise_alert.sql");
        assertThat(migration).isEqualTo(block);

        String sql = migration.substring(migration.indexOf("CREATE FUNCTION"));
        assertThat(sql)
                .startsWith("CREATE FUNCTION admin.raise_alert(p_kind text, p_severity text, p_subject_type text, "
                        + "p_subject_id uuid,\n")
                .contains("RETURNS uuid LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp")
                .containsOnlyOnce("INSERT INTO admin.admin_alert(")
                .doesNotContain("acknowledged")
                .doesNotContain("UPDATE ")
                .doesNotContain("DROP ")
                .doesNotContain("ALTER ")
                .doesNotContain("GRANT")
                .doesNotContain("REVOKE")
                .doesNotContain("TRIGGER");
    }

    /**
     * v1.1.37 (E7-113): the migration is the model's own block, byte for byte; the table model has the column, its
     * check and the partial unique index; each of the four functions is its previous definition plus exactly the
     * superseded-session lines, and both constraints keep their names with a current-sessions predicate.
     */
    @Test
    void operatingSessionSupersessionMigrationIsTheModelsV1137Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_37_operating_session_supersession\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.37 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        String migration = classpath("db/migration/V202610171400__operating_session_supersession.sql");
        assertThat(migration).isEqualTo(block);

        int tableStart = model.indexOf("<table name=\"operating_session\" layers");
        String table = model.substring(tableStart, model.indexOf("</table>", tableStart));
        assertThat(table).contains("<column name=\"superseded_at\">")
                .contains("<constraint name=\"ck_operating_session_superseded_after_generation\"")
                .doesNotContain("<constraint name=\"uq_operating_session_day\"");
        assertThat(model).contains("<index name=\"uq_operating_session_day\" table=\"venue.operating_session\"")
                .contains("<predicate> <![CDATA[superseded_at IS NULL]]> </predicate>");
        assertThat(migration).contains("ADD COLUMN superseded_at timestamp with time zone;")
                .contains("DROP CONSTRAINT uq_operating_session_day;")
                .contains("CREATE UNIQUE INDEX uq_operating_session_day ON venue.operating_session\n"
                        + "    USING btree (venue_id, operating_day)\n    WHERE superseded_at IS NULL;")
                .contains("ADD CONSTRAINT ex_session_no_overlap\n"
                        + "    EXCLUDE USING gist (venue_id WITH =, session_period WITH &&)\n"
                        + "    WHERE (superseded_at IS NULL);")
                .doesNotContain("UPDATE ")
                .doesNotContain("DISABLE TRIGGER")
                .doesNotContain("GRANT");

        String baseline = classpath("db/migration/V1__baseline.sql");
        String identifiers = classpath("db/migration/V202609291200__guard_error_identifiers.sql");
        assertAddedLinesOnly(baseline, migration, "CREATE OR REPLACE FUNCTION venue.guard_operating_session()",
                " -- v1.1.37: supersession is set once, on a referenced session only, and a superseded session never "
                        + "changes again.\n"
                        + " IF TG_OP='UPDATE' AND OLD.superseded_at IS NOT NULL AND NEW IS DISTINCT FROM OLD THEN\n"
                        + "   RAISE EXCEPTION 'A superseded Operating Session is history and never changes';\n"
                        + " END IF;\n"
                        + " IF TG_OP='UPDATE' AND NEW.superseded_at IS NOT NULL AND OLD.superseded_at IS NULL"
                        + " AND NOT v_referenced THEN\n"
                        + "   RAISE EXCEPTION 'Only a referenced Operating Session is superseded; an unreferenced one is "
                        + "regenerated';\n"
                        + " END IF;\n");
        assertAddedLinesOnly(baseline, migration, "CREATE OR REPLACE FUNCTION booking.validate_booking_insert_snapshot()",
                "        IF os.superseded_at IS NOT NULL THEN  -- v1.1.37: a new booking never snapshots superseded "
                        + "history\n"
                        + "            RAISE EXCEPTION 'a new booking cannot snapshot a superseded Operating Session';\n"
                        + "        END IF;\n",
                "              AND s.superseded_at IS NULL  -- v1.1.37: only a current session is published\n");
        assertAddedLinesOnly(baseline, migration, "CREATE OR REPLACE FUNCTION operations.guard_emergency_lifecycle()",
                "       AND s.superseded_at IS NULL  -- v1.1.37: the current session, never a superseded historical one\n");
        String intake = "CREATE OR REPLACE FUNCTION booking.validate_online_booking_intake()";
        assertThat(function(migration, intake)).isEqualTo(function(identifiers, intake).replace(
                "s.session_period @> NEW.created_at\n", "s.session_period @> NEW.created_at AND s.superseded_at IS NULL\n"));
    }

    /**
     * v1.1.41 (E7-71): the migration is the model's own block, byte for byte, and only adds the BAN_EXTENDED catalogue
     * row - the catalogue is append-only, so nothing is updated, deleted or redefined.
     */
    @Test
    void banExtendedNotificationMigrationIsTheModelsV1141Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_41_ban_extended_notification\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.41 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        String migration = classpath("db/migration/V202611171200__ban_extended_notification.sql");
        assertThat(migration).isEqualTo(block);
        assertThat(migration.substring(migration.indexOf("INSERT INTO")))
                .startsWith("INSERT INTO notification.notification_catalogue(")
                .containsOnlyOnce("('BAN_EXTENDED','NONE',ARRAY['CUSTOMER']::text[],ARRAY['IN_APP','PUSH']::text[],"
                        + "ARRAY['IN_APP','PUSH']::text[],false,")
                .doesNotContain("UPDATE ")
                .doesNotContain("DELETE ")
                .doesNotContain("CREATE ")
                .doesNotContain("DROP ")
                .doesNotContain("ALTER ")
                .doesNotContain("GRANT");
    }

    /**
     * v1.1.42 (E7-71, PO decision 19 Oct 2026): the migration is the model's own block, byte for byte, and redefines
     * only {@code trust.guard_booking_ban_eligibility}: V1's final definition plus exactly the start block.
     */
    @Test
    void banGuardMigrationIsTheModelsV1142Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_42_ban_guard_lets_a_confirmed_booking_start\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.42 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        String migration = classpath("db/migration/V202611171300__ban_guard_lets_a_confirmed_booking_start.sql");
        assertThat(migration).isEqualTo(block);
        String guard = "CREATE OR REPLACE FUNCTION trust.guard_booking_ban_eligibility()";
        String baseline = classpath("db/migration/V1__baseline.sql");
        String previous = baseline.substring(baseline.lastIndexOf(guard));
        previous = previous.substring(0, previous.indexOf("$function$;\n") + "$function$;\n".length());
        String added = """
                    -- v1.1.42 (E7-71, PO decision 19 Oct 2026): a start is not a new or stronger commitment - a CONFIRMED booking the
                    -- Ban cascade left (its startAt was not in the future) is treated as started and its late T4 still starts it.
                    IF TG_OP = 'UPDATE' AND OLD.status = 'CONFIRMED' AND NEW.status = 'ACTIVE' THEN
                        RETURN NEW;
                    END IF;
                """;
        String migrated = function(migration, guard);
        assertThat(migrated).containsOnlyOnce(added);
        assertThat(migrated.replace(added, "")).isEqualTo(previous);
        assertThat(migration.substring(migration.indexOf(guard) + guard.length()))
                .doesNotContain("CREATE ").doesNotContain("DROP ").doesNotContain("ALTER ").doesNotContain("GRANT");
    }

    /** {@code open}'s definition in {@code migration} is its definition in {@code earlier} plus exactly {@code lines}. */
    /**
     * v1.1.39 (E7-66 PR 3, PCR-009): the migration is the model's own block, byte for byte; the table model has the
     * nullable refund_id and the new check; assert_user and guard_audit_origin are their V1 definitions plus exactly
     * the Wallet-payment lines; no grant (the security baseline grants the new producer).
     */
    @Test
    void walletBookingFeePaymentMigrationIsTheModelsV1139Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_39_wallet_booking_fee_payment\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.39 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        String migration = classpath("db/migration/V202610241200__wallet_booking_fee_payment.sql");
        assertThat(migration).isEqualTo(block);

        int tableStart = model.indexOf("<table name=\"wallet_transaction\" layers");
        String table = model.substring(tableStart, model.indexOf("</table>", tableStart));
        assertThat(table).contains("<column name=\"refund_id\">")
                .contains("<constraint name=\"ck_wallet_tx_source\"")
                .contains("cause='BOOKING_FEE_PAYMENT' AND amount<0 AND refund_id IS NULL AND balance_after>=0")
                .doesNotContain("ck_wallet_tx_launch_source");
        assertThat(migration).contains("ALTER TABLE loyalty.wallet_transaction ALTER COLUMN refund_id DROP NOT NULL;")
                .contains("DROP CONSTRAINT ck_wallet_tx_launch_source;")
                .contains("CREATE OR REPLACE FUNCTION loyalty.pay_fee_from_wallet(p_booking uuid)")
                .doesNotContain("GRANT")
                .doesNotContain("DISABLE TRIGGER");

        String baseline = classpath("db/migration/V1__baseline.sql");
        // one block inserted into the Wallet loop, from its comment to its CONTINUE; everything else is V1's
        String first = "   -- v1.1.39 (PCR-009): a Wallet payment of a Booking Fee is bound";
        String last = "     CONTINUE;\n   END IF;\n";
        String added = migration.substring(migration.indexOf(first), migration.indexOf(last) + last.length());
        assertThat(added).contains("IF rr.cause='BOOKING_FEE_PAYMENT' THEN")
                .contains("rc.provider='WALLET'")
                .contains("a.action='BOOKING_FEE_WALLET_PAYMENT'")
                .contains("o.event_type='LOYALTY_WALLET_LEDGER_COMMITTED'");
        assertAddedLinesOnly(baseline, migration, "CREATE OR REPLACE FUNCTION loyalty.assert_user(p_user uuid)",
                added);
        String audit = "CREATE OR REPLACE FUNCTION loyalty.guard_audit_origin()";
        assertAddedLinesOnly(baseline.substring(baseline.lastIndexOf(audit)), migration, audit,
                " -- v1.1.39 (PCR-009): the Wallet payment audit is private-producer only too.\n"
                        + " IF NEW.action='BOOKING_FEE_WALLET_PAYMENT' THEN\n"
                        + "   PERFORM loyalty.require_write('audit.audit_event',NEW.id::text);\n"
                        + " END IF;\n");
    }

    /**
     * v1.1.40 (E7-68, PCR-010): the migration is the model's own block, byte for byte; the model has the new table, the
     * refund's Points column and check, the two Points causes and the new foreign keys under the migration's names; no
     * grant (the security baseline grants the new functions and table) and no trigger switched off.
     */
    @Test
    void pointsPayBookingFeeMigrationIsTheModelsV1140Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_40_points_pay_booking_fee\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.40 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        String migration = classpath("db/migration/V202610251200__points_pay_booking_fee.sql");
        assertThat(migration).isEqualTo(block);

        int tableStart = model.indexOf("<table name=\"booking_fee_points_payment\" layers");
        assertThat(tableStart).as("the new table in the model").isPositive();
        String table = model.substring(tableStart, model.indexOf("</table>", tableStart));
        assertThat(table).contains("<column name=\"half_hours_paid\">")
                .contains("<constraint name=\"uq_fee_points_payment_booking\"")
                .contains("<constraint name=\"uq_fee_points_payment_tx\"")
                .contains("<constraint name=\"ck_fee_points_payment_shape\"");
        int refundStart = model.indexOf("<table name=\"booking_fee_refund\" layers");
        assertThat(model.substring(refundStart, model.indexOf("</table>", refundStart)))
                .contains("<column name=\"points_transaction_id\">")
                .contains("<constraint name=\"ck_fee_refund_points\"");
        assertThat(model).contains("cause IN ('ATTENDED_COMPLETION','REFERRAL_SIGNUP','COMPENSATION','ADMIN',"
                        + "'BOOKING_FEE_PAYMENT','BOOKING_FEE_REFUND')")
                .contains("<index name=\"ux_fee_refund_points_tx\"");
        for (String fk : List.of("fk_fee_points_payment_booking", "fk_fee_points_payment_user",
                "fk_fee_points_payment_tx", "fk_fee_points_payment_config", "fk_fee_refund_points_tx")) {
            assertThat(model).contains("<constraint name=\"" + fk + "\" type=\"fk-constr\"");
            assertThat(migration).contains("ADD CONSTRAINT " + fk + " FOREIGN KEY");
        }
        assertThat(migration).contains("CREATE TABLE loyalty.booking_fee_points_payment (")
                .contains("CREATE OR REPLACE FUNCTION config.booking_fee_for(p_minutes integer,p_at timestamptz)")
                .contains("CREATE OR REPLACE FUNCTION loyalty.pay_booking_fee(p_booking uuid)")
                .doesNotContain("GRANT")
                .doesNotContain("DISABLE TRIGGER");
        // every function it redefines, once; the previous definitions stay in their own migrations
        for (String redefined : List.of("booking.validate_online_booking_intake()", "loyalty.configure(",
                "loyalty.post_points(", "loyalty.record_refund(", "loyalty.settle_refund(", "loyalty.record_fee_receipt(",
                "loyalty.assert_booking(", "loyalty.assert_user(", "loyalty.pay_fee_from_wallet(")) {
            function(migration, "CREATE OR REPLACE FUNCTION " + redefined);
        }
    }

    /**
     * v1.1.43 (E7-124, PCR-013): the migration is the model's own block, byte for byte; the model has the new table, its
     * check, primary key, foreign key and relationship under the migration's names; no grant, no trigger switched off,
     * and no existing function or table redefined (the acceptance is a table of its own).
     */
    @Test
    void termsAcceptanceMigrationIsTheModelsV1143Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_43_terms_acceptance\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.43 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        String migration = classpath("db/migration/V202611171400__terms_acceptance.sql");
        assertThat(migration).isEqualTo(block);

        int tableStart = model.indexOf("<table name=\"terms_acceptance\" layers");
        assertThat(tableStart).as("the new table in the model").isPositive();
        String table = model.substring(tableStart, model.indexOf("</table>", tableStart));
        assertThat(table).contains("<schema name=\"iam\"/>")
                .contains("<column name=\"user_id\" not-null=\"true\">")
                .contains("<column name=\"terms_version\" not-null=\"true\">")
                .contains("<column name=\"accepted_at\" not-null=\"true\">")
                .contains("<constraint name=\"terms_acceptance_pk\" type=\"pk-constr\"")
                .contains("<constraint name=\"ck_terms_acceptance_version\" type=\"ck-constr\"");
        assertThat(model).contains("<constraint name=\"fk_terms_acceptance_user\" type=\"fk-constr\"")
                .contains("reference-fk=\"fk_terms_acceptance_user\"");
        assertThat(migration).contains("CREATE TABLE iam.terms_acceptance (")
                .contains("CONSTRAINT terms_acceptance_pk PRIMARY KEY (user_id)")
                .contains("CONSTRAINT ck_terms_acceptance_version CHECK")
                .contains("ADD CONSTRAINT fk_terms_acceptance_user FOREIGN KEY (user_id)")
                .contains("CREATE OR REPLACE FUNCTION iam.guard_terms_acceptance()")
                .doesNotContain("GRANT")
                .doesNotContain("DISABLE TRIGGER")
                .doesNotContain("ALTER TABLE iam.user_account");
        assertThat(migration.split("CREATE OR REPLACE FUNCTION", -1)).as("one new function only").hasSize(2);
    }

    /**
     * v1.1.44 (E7-81): the migration is the model's own block, byte for byte; both tables model deleted_at; every
     * function it redefines is its previous definition (V1's, or V202609291200's for guard_maintenance_window) plus only
     * the soft-delete lines - nothing removed or rewritten; no grant and no trigger switched off.
     */
    @Test
    void maintenanceClosureSoftDeleteMigrationIsTheModelsV1144Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_44_maintenance_closure_soft_delete\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.44 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        String migration = classpath("db/migration/V202611201200__maintenance_closure_soft_delete.sql");
        assertThat(migration).isEqualTo(block);
        for (String table : new String[] {"maintenance_window", "venue_closure"}) {
            int tableStart = model.indexOf("<table name=\"" + table + "\" layers");
            assertThat(model.substring(tableStart, model.indexOf("</table>", tableStart)))
                    .as(table).contains("<column name=\"deleted_at\">");
            assertThat(migration).contains("ALTER TABLE operations." + table
                    + " ADD COLUMN deleted_at timestamp with time zone;");
        }
        assertThat(migration).doesNotContain("GRANT").doesNotContain("DISABLE TRIGGER").doesNotContain("DELETE FROM");

        String baseline = classpath("db/migration/V1__baseline.sql");
        String guards = classpath("db/migration/V202609291200__guard_error_identifiers.sql");
        String m = "       AND m.deleted_at IS NULL\n";
        assertAddedLinesOnly(baseline, migration,
                "CREATE OR REPLACE FUNCTION operations.maintenance_union_minutes_in_window(", m);
        assertAddedLinesOnly(baseline, migration,
                "CREATE OR REPLACE FUNCTION operations.maintenance_candidate_max_rolling_minutes(", m);
        assertAddedLinesOnly(guards, migration, "CREATE OR REPLACE FUNCTION operations.guard_maintenance_window()",
                "              AND c.deleted_at IS NULL\n");
        assertAddedLinesOnly(baseline, migration,
                "CREATE OR REPLACE FUNCTION operations.assert_venue_closure_affected_set_resolved()", """
                    -- v1.1.44 (E7-81): a deleted Closure blocks nothing, so it has no affected set to resolve.
                    IF EXISTS (SELECT 1 FROM operations.venue_closure c WHERE c.id = NEW.id AND c.deleted_at IS NOT NULL) THEN
                        RETURN NULL;
                    END IF;
                """);
        assertAddedLinesOnly(baseline, migration,
                "CREATE OR REPLACE FUNCTION inventory.validate_operational_reservation_owner()", """
                        -- v1.1.44 (E7-81): a deleted Maintenance window holds no active guard row.
                        IF EXISTS (SELECT 1 FROM operations.maintenance_window m WHERE m.id = NEW.maintenance_id AND m.deleted_at IS NOT NULL) THEN
                            RAISE EXCEPTION 'A deleted Maintenance window cannot hold an active MAINTENANCE reservation';
                        END IF;
                """, """
                        -- v1.1.44 (E7-81): a deleted Closure holds no active guard row.
                        IF EXISTS (SELECT 1 FROM operations.venue_closure c WHERE c.id = NEW.closure_id AND c.deleted_at IS NOT NULL) THEN
                            RAISE EXCEPTION 'A deleted Closure cannot hold an active CLOSURE reservation';
                        END IF;
                """);
        assertAddedLinesOnly(baseline, migration,
                "CREATE OR REPLACE FUNCTION operations.assert_operational_guard_rows_match_owner()", """
                        -- v1.1.44 (E7-81): the delete released the window's guard row in the same transaction.
                        IF NEW.deleted_at IS NOT NULL AND EXISTS (
                            SELECT 1 FROM inventory.resource_reservation rr
                            WHERE rr.active_flag AND rr.reservation_type = 'MAINTENANCE' AND rr.maintenance_id = NEW.id
                        ) THEN
                            RAISE EXCEPTION 'A deleted Maintenance window still holds an active MAINTENANCE guard row';
                        END IF;
                """, """
                        -- v1.1.44 (E7-81): the delete released the Closure's guard rows in the same transaction.
                        IF NEW.deleted_at IS NOT NULL AND EXISTS (
                            SELECT 1 FROM inventory.resource_reservation rr
                            WHERE rr.active_flag AND rr.reservation_type = 'CLOSURE' AND rr.closure_id = NEW.id
                        ) THEN
                            RAISE EXCEPTION 'A deleted Closure still holds an active CLOSURE guard row';
                        END IF;
                """);
        String owner = "CREATE OR REPLACE FUNCTION operations.assert_owner_review_resolution()";
        String ownerMigrated = function(migration, owner);
        assertThat(ownerMigrated.split("AND m.deleted_at IS NULL\n", -1)).as("both Maintenance reads").hasSize(3);
        assertThat(ownerMigrated.replace("              AND m.deleted_at IS NULL\n", ""))
                .isEqualTo(function(baseline, owner));
        String conversion = "CREATE OR REPLACE FUNCTION operations.assert_emergency_conversion_target_exists()";
        assertAddedLinesOnly(baseline, migration, conversion, "              AND m.deleted_at IS NULL\n",
                "              AND c.deleted_at IS NULL\n");
        assertAddedLinesOnly(baseline, migration, "CREATE OR REPLACE FUNCTION tournament.assert_resources_operational(",
                "           AND c.deleted_at IS NULL\n");
        assertThat(migration.split("CREATE OR REPLACE FUNCTION", -1)).as("one new function, nine redefined")
                .hasSize(11);
    }

    /**
     * v1.1.45 (E7-82): the migration is the model's own block, byte for byte; it adds one helper and redefines
     * {@code operations.guard_emergency_lifecycle} as its V202610171400 definition with exactly two lines changed -
     * {@code declared_at} and {@code ended_at} take the command instant; nothing else, no grant, no trigger.
     */
    @Test
    void emergencyCommandInstantMigrationIsTheModelsV1145Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_45_emergency_command_instant\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.45 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        String migration = classpath("db/migration/V202611201600__emergency_command_instant.sql");
        assertThat(migration).isEqualTo(block);
        String guard = "CREATE OR REPLACE FUNCTION operations.guard_emergency_lifecycle()";
        String previous = function(classpath("db/migration/V202610171400__operating_session_supersession.sql"), guard);
        String migrated = function(migration, guard);
        assertThat(migrated.replace("NEW.declared_at := operations.emergency_command_now();",
                        "NEW.declared_at := statement_timestamp();")
                .replace("NEW.ended_at := operations.emergency_command_now();", "NEW.ended_at := statement_timestamp();"))
                .isEqualTo(previous);
        assertThat(migrated.split("operations\\.emergency_command_now\\(\\)", -1)).as("two lines changed").hasSize(3);
        assertThat(migration.split("CREATE OR REPLACE FUNCTION", -1)).as("one new function, one redefined").hasSize(3);
        assertThat(migration).doesNotContain("GRANT").doesNotContain("DROP ").doesNotContain("ALTER ")
                .doesNotContain("TRIGGER");
    }

    /**
     * v1.1.46 (E7-83): the migration is the model's own block, byte for byte; {@code technical.guard_scheduled_job} is
     * its V202610091200 definition with one more permitted attempt change (back to 0 on FAILED -> PENDING, under the
     * write token), and {@code technical.job_rearm} resets the attempts of a FAILED job only; nothing else.
     */
    @Test
    void jobRearmFailedRestartsAttemptsMigrationIsTheModelsV1146Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_46_job_rearm_failed_restarts_attempts\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.46 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        String migration = classpath("db/migration/V202611202100__job_rearm_failed_restarts_attempts.sql");
        assertThat(migration).isEqualTo(block);

        String guard = "CREATE OR REPLACE FUNCTION technical.guard_scheduled_job()";
        String previous = function(classpath("db/migration/V202610091200__scheduled_job_finish_and_correlation.sql"),
                guard);
        String added = "\n      AND NOT (NEW.attempt=0 AND NEW.status='PENDING' AND OLD.status='FAILED'"
                + "\n      AND technical.has_write('technical.scheduled_job',OLD.id::text))";
        String migrated = function(migration, guard);
        assertThat(migrated).containsOnlyOnce(added);
        assertThat(migrated.replace(added, "")).as("the V202610091200 guard plus one condition").isEqualTo(previous);

        String rearm = function(migration, "CREATE OR REPLACE FUNCTION technical.job_rearm(p_job uuid,p_due_at timestamptz)");
        assertThat(rearm).contains("attempt=CASE WHEN status='FAILED' THEN 0 ELSE attempt END")
                .contains("WHERE id=p_job AND status IN ('PAUSED','FAILED');")
                .contains("RAISE EXCEPTION 'Only a PAUSED or FAILED job can be re-armed';")
                .contains("technical.enter_write('technical.scheduled_job',p_job::text)")
                .contains("technical.leave_write(tok)");
        assertThat(migration.split("CREATE OR REPLACE FUNCTION", -1)).as("two functions redefined").hasSize(3);
        assertThat(migration).doesNotContain("GRANT").doesNotContain("DROP ").doesNotContain("ALTER ")
                .doesNotContain("TRIGGER");
    }

    /**
     * v1.1.47 (E7-102, PCR-014): the migration is the model's own block, byte for byte; the model has the new table
     * with its keys, checks, partial unique index, foreign keys and relationships; one new function (the guard), no
     * grant (the security baseline grants every review table), no change to an existing table and no trigger off.
     */
    @Test
    void reviewAuthorBlockMigrationIsTheModelsV1147Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_47_review_author_block\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.47 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        String migration = classpath("db/migration/V202611271200__review_author_block.sql");
        assertThat(migration).isEqualTo(block);

        int tableStart = model.indexOf("<table name=\"review_author_block\" layers");
        assertThat(tableStart).as("the new table in the model").isPositive();
        String table = model.substring(tableStart, model.indexOf("</table>", tableStart));
        assertThat(table).contains("<schema name=\"review\"/>")
                .contains("<column name=\"id\" not-null=\"true\">")
                .contains("<column name=\"customer_user_id\" not-null=\"true\">")
                .contains("<column name=\"blocked_user_id\" not-null=\"true\">")
                .contains("<column name=\"blocked_at\" not-null=\"true\">")
                .contains("<column name=\"unblocked_at\">")
                .contains("<constraint name=\"review_author_block_pk\" type=\"pk-constr\"")
                .contains("<constraint name=\"ck_review_author_block_self\" type=\"ck-constr\"")
                .contains("<constraint name=\"ck_review_author_block_window\" type=\"ck-constr\"");
        assertThat(model).contains("<index name=\"ux_review_author_block_open\"")
                .contains("<constraint name=\"fk_review_author_block_customer\" type=\"fk-constr\"")
                .contains("<constraint name=\"fk_review_author_block_blocked\" type=\"fk-constr\"")
                .contains("reference-fk=\"fk_review_author_block_customer\"")
                .contains("reference-fk=\"fk_review_author_block_blocked\"");
        assertThat(migration).contains("CREATE TABLE review.review_author_block (")
                .contains("CONSTRAINT review_author_block_pk PRIMARY KEY (id)")
                .contains("CONSTRAINT ck_review_author_block_self CHECK (customer_user_id <> blocked_user_id)")
                .contains("CREATE UNIQUE INDEX ux_review_author_block_open ON review.review_author_block")
                .contains("WHERE (unblocked_at IS NULL)")
                .contains("ADD CONSTRAINT fk_review_author_block_customer FOREIGN KEY (customer_user_id)")
                .contains("ADD CONSTRAINT fk_review_author_block_blocked FOREIGN KEY (blocked_user_id)")
                .contains("CREATE OR REPLACE FUNCTION review.guard_review_author_block()")
                .doesNotContain("GRANT")
                .doesNotContain("DISABLE TRIGGER")
                .doesNotContain("ALTER TABLE review.review ")
                .doesNotContain("DROP ");
        assertThat(migration.split("CREATE OR REPLACE FUNCTION", -1)).as("one new function only").hasSize(2);
    }

    /**
     * v1.1.48 (E7-90, PO decision F3): the migration is the model's own block, byte for byte;
     * {@code tournament.highest_current_cancellation_reason} is its last V1 definition plus the boundary flag - set when
     * the checkpoint or the start is decided - that lets an Emergency in force there count whatever its declared
     * period; nothing else.
     */
    @Test
    void tournamentBoundaryEmergencyInForceMigrationIsTheModelsV1148Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_48_tournament_boundary_emergency_in_force\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.48 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        String migration = classpath("db/migration/V202611281200__tournament_boundary_emergency_in_force.sql");
        assertThat(migration).isEqualTo(block);

        String resolver = "CREATE OR REPLACE FUNCTION tournament.highest_current_cancellation_reason(";
        String baseline = classpath("db/migration/V1__baseline.sql");
        int last = baseline.lastIndexOf(resolver);
        String previous = baseline.substring(last, baseline.indexOf("$function$;\n", last) + "$function$;\n".length());
        String migrated = function(migration, resolver);
        String overlap = "AND tstzrange(t.start_at,t.end_at,'[)') && e.declared_period\n";
        String either = "AND (v_at_boundary OR tstzrange(t.start_at,t.end_at,'[)') && e.declared_period)\n";
        assertThat(migrated.split(java.util.regex.Pattern.quote(either), -1)).as("the two Emergency checks")
                .hasSize(3);
        assertThat(migrated.replace("    v_at_boundary boolean := false;\n", "")
                .replace("        v_at_boundary := true;\n", "")
                .replace(either, overlap))
                .as("the last V1 resolver plus the boundary flag").isEqualTo(previous);
        assertThat(migration.split("CREATE OR REPLACE FUNCTION", -1)).as("one function redefined").hasSize(2);
        assertThat(migration).doesNotContain("GRANT").doesNotContain("DROP ").doesNotContain("ALTER ")
                .doesNotContain("TRIGGER");
    }

    /**
     * v1.1.49 (E7-127, PCR-016): the migration is the model's own block, byte for byte; {@code ACCOUNT_DELETED} joins the
     * three closed reason lists - V1's text plus that one value, in the migration and in the table model alike -, and
     * the fee treatment, the Late Confirmation check and the transition guard are their previous definitions plus
     * exactly the {@code ACCOUNT_DELETED} lines. No other object, no grant, no stored row.
     */
    @Test
    void accountDeletedReasonMigrationIsTheModelsV1149Block() throws IOException {
        String model = docs("E7GZ-PS-Database-v1.1.27-REVIEW-FIXES.dbm");
        String open = "<genericsql name=\"v1_1_49_booking_reason_account_deleted\">\n\t<definition> <![CDATA[\n";
        int start = model.indexOf(open);
        assertThat(start).as("v1.1.49 block in the .dbm").isPositive();
        String block = model.substring(start + open.length(), model.indexOf("]]> </definition>", start));
        String migration = classpath("db/migration/V202612241200__booking_reason_account_deleted.sql");
        assertThat(migration).isEqualTo(block);

        String baseline = classpath("db/migration/V1__baseline.sql");
        for (List<String> list : List.of(List.of("booking.booking", "ck_booking_terminal_reason_values"),
                List.of("booking.booking_history", "ck_booking_history_terminal_reason_values"),
                List.of("loyalty.booking_fee_refund", "ck_booking_fee_refund_terminal_reason"))) {
            String table = list.get(0);
            String check = "CONSTRAINT " + list.get(1) + " CHECK (";
            int at = baseline.indexOf(check);
            assertThat(at).as(check).isPositive();
            String v1 = baseline.substring(at, baseline.indexOf(",\n", at));
            String now = v1.replace("'USER_BANNED',", "'USER_BANNED','ACCOUNT_DELETED',");
            assertThat(now).as("%s lists USER_BANNED once", list.get(1)).hasSize(v1.length() + "'ACCOUNT_DELETED',".length());
            assertThat(migration).contains("ALTER TABLE " + table + " DROP CONSTRAINT " + list.get(1) + ";\n"
                    + "ALTER TABLE " + table + " ADD " + now + ";\n");
            assertThat(model).contains("<constraint name=\"" + list.get(1) + "\" type=\"ck-constr\" table=\"" + table
                    + "\">\n\t\t\t<expression> <![CDATA[" + now.substring(check.length(), now.length() - 1)
                    + "]]> </expression>");
        }

        assertAddedLinesOnly(baseline, migration,
                "CREATE OR REPLACE FUNCTION booking.expected_fee_treatment(p_terminal_reason text)",
                "    WHEN p_terminal_reason = 'ACCOUNT_DELETED' THEN 'NOT_APPLICABLE'\n");
        assertAddedLinesOnly(baseline, migration,
                "CREATE OR REPLACE FUNCTION booking.assert_late_confirmation_row(p_late_confirmation_id uuid)",
                "                'ACCOUNT_DELETED',\n");
        assertAddedLinesOnly(classpath("db/migration/V202610102240__manual_booking_active_cancel.sql"), migration,
                "CREATE OR REPLACE FUNCTION booking.guard_booking_transition()",
                "    OR (NEW.source='ONLINE' AND r='ACCOUNT_DELETED')  -- PCR-016: releases the resource and the commitment\n",
                "    OR (NEW.source='ONLINE' AND r='ACCOUNT_DELETED')  -- PCR-016: no Late Confirm can follow\n",
                "    OR (NEW.source='ONLINE' AND r='ACCOUNT_DELETED')  -- PCR-016: releases the hold and the commitment\n",
                "    OR (NEW.source='ONLINE' AND r='ACCOUNT_DELETED')  -- PCR-016: before Start only (below)\n",
                """
                 -- PCR-016 item 1: account deletion cancels a CONFIRMED Booking only while now < startAt; a started one continues.
                 IF OLD.status='CONFIRMED' AND NEW.status='CANCELLED' AND r='ACCOUNT_DELETED' AND now() >= OLD.start_at THEN
                   RAISE EXCEPTION 'Account deletion cancels a CONFIRMED Booking only before Start Time';
                 END IF;
                """);

        String sql = String.join("\n", migration.lines().filter(line -> !line.startsWith("--")).toList());
        assertThat(sql.split("CREATE OR REPLACE FUNCTION", -1)).as("three functions redefined").hasSize(4);
        assertThat(sql.split("ALTER TABLE", -1)).as("three lists, each dropped and added").hasSize(7);
        assertThat(sql).doesNotContain("GRANT").doesNotContain("REVOKE").doesNotContain("TRIGGER ")
                .doesNotContain("begin_command").doesNotContain("INSERT INTO").doesNotContain("DELETE FROM")
                .doesNotContain("UPDATE booking.").doesNotContain("UPDATE loyalty.");
    }

    private static void assertAddedLinesOnly(String earlier, String migration, String open, String... lines) {
        String migrated = function(migration, open);
        String stripped = migrated;
        for (String line : lines) {
            assertThat(migrated).as(open).containsOnlyOnce(line);
            stripped = stripped.replace(line, "");
        }
        assertThat(stripped).as("%s is its previous definition plus the v1.1.37 lines", open)
                .isEqualTo(function(earlier, open));
    }

    /** One {@code CREATE OR REPLACE FUNCTION ... $function$;} definition, from its first line to its end. */
    private static String function(String sql, String open) {
        int start = sql.indexOf(open);
        assertThat(start).as(open).isNotNegative();
        assertThat(sql.indexOf(open, start + 1)).as("%s defined once", open).isNegative();
        return sql.substring(start, sql.indexOf("$function$;\n", start) + "$function$;\n".length());
    }

    private static String classpath(String resource) throws IOException {
        try (InputStream in = MigrationFilesTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as(resource).isNotNull();
            return normalise(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static String docs(String file) throws IOException {
        return normalise(Files.readString(RepoFiles.get("docs/04-erd/physical/" + file)));
    }

    private static String normalise(String s) {
        return s.replace("\r\n", "\n");
    }
}
