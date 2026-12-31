package com.reboot.donation;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.reboot.donation.DonationService.*;
import com.reboot.donation.Donation.Status;
import com.reboot.donation.DonationService.Error;

@Component
class DonationQueries {
    record Summary(UUID id, Status status, long version, String pendingAction) {}
    record Detail(UUID id, Status status, long version, String pendingAction, UUID deviceId, UUID publicationId,
                  UUID donorId, UUID recipientOrganizationId, UUID requesterId, String purpose,
                  Instant createdAt, Instant updatedAt) {}
    record Page(List<Summary> items, String nextCursor) {}
    private record Entry(Summary summary, OffsetDateTime created) {}

    private static final String SELECT = """
            select d.*,case when o.phase in ('RESERVING','HOLDING') then 'ACCEPT'
                when o.phase='RELEASING' then 'RELEASE'
                when o.phase in ('CLOSING','TRANSFERRING') then 'TRANSFER' end as pending
            from donation d left join donation_operation o
              on o.donation_id=d.id and o.phase not in ('DONE','ABORTED')
            """;
    private final JdbcTemplate db;
    private final String secret;
    DonationQueries(JdbcTemplate db,@Value("${donation.cursor-secret:}") String secret) {
        this.db=db;
        this.secret=secret;
    }

    Detail detail(Donation authorized) {
        return db.queryForObject(SELECT+" where d.id=?",(r,i) -> {
            Donation d = DonationStore.row(r,i);
            return new Detail(d.id(),d.status(),d.version(),r.getString("pending"),d.listing().deviceId(),
                    d.listing().publicationId(),d.listing().donorId(),d.recipientId(),d.requesterId(),d.purpose(),
                    r.getTimestamp("created_at").toInstant(),r.getTimestamp("updated_at").toInstant());
        },authorized.id());
    }

    Page page(Actor actor, Status status, int limit, String cursor) {
        if (limit<1 || limit>20) throw new Failure(Error.VALIDATION_FAILED);
        PageCursor codec = new PageCursor(secret,actor.userId()+"|"+actor.organizationId()+"|"+status+"|"+limit);
        String sql = SELECT;
        List<Object> args = new ArrayList<>();
        if (actor.organizationId()==null) {
            sql += " where d.donor_id=?";
            args.add(actor.userId());
        } else {
            sql += " where d.recipient_organization_id=? and d.donor_id<>?";
            args.add(actor.organizationId());
            args.add(actor.userId());
        }
        if (status!=null) {
            sql += " and d.status=?";
            args.add(status.name());
        }
        if (cursor!=null) {
            String[] parts = codec.decode(cursor).split("[|]",-1);
            if (parts.length!=2) throw new Failure(Error.BAD_REQUEST);
            try {
                args.add(OffsetDateTime.parse(parts[0]));
                args.add(DonationSecurity.uuid(parts[1]));
            } catch (java.time.DateTimeException | IllegalArgumentException invalid) {
                throw new Failure(Error.BAD_REQUEST);
            }
            sql += " and (d.created_at,d.id)<(?,?)";
        }
        args.add(limit+1);
        var rows = db.query(sql+" order by d.created_at desc,d.id desc limit ?",(r,i) ->
                new Entry(new Summary(r.getObject("id",UUID.class),Status.valueOf(r.getString("status")),
                        r.getLong("version"),r.getString("pending")),r.getObject("created_at",OffsetDateTime.class)),
                args.toArray());
        String next = null;
        if (rows.size()>limit) {
            Entry last = rows.get(limit-1);
            next = codec.encode(last.created()+"|"+last.summary().id());
        }
        return new Page(rows.stream().limit(limit).map(Entry::summary).toList(),next);
    }
}
