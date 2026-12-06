package cn.normanclub.business;

import java.util.List;
import java.util.stream.IntStream;
import cn.normanclub.business.Rows.Event;
import cn.normanclub.business.Rows.Income;
import cn.normanclub.business.Rows.Member;
import cn.normanclub.business.Rows.Order;
import cn.normanclub.business.Rows.Profile;
import cn.normanclub.security.Actor;
import cn.normanclub.security.Crypto;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrderViewsBatchTest {
    private final CatalogMapper catalog = mock(CatalogMapper.class);
    private final OrderMapper orders = mock(OrderMapper.class);
    private final LedgerMapper ledger = mock(LedgerMapper.class);
    private final Crypto crypto = mock(Crypto.class);
    private final OrderViews views = new OrderViews(orders, ledger, JsonMapper.builder().build(), crypto, catalog);
    private final Actor member = new Actor("user", "Member", "user", "player", "", "user", true);

    @Test void pageOf500OffersLoadsTeamsAndEventsInTwoQueriesAndReusesMemberProfile() {
        var batch = IntStream.range(0, 500).mapToObj(i -> order("order-" + i)).toList();
        var ids = batch.stream().map(o -> o.id).toList();
        when(orders.membersForOrders(ids)).thenReturn(List.of());
        when(orders.eventsForOrders(ids)).thenReturn(List.of());
        var profile = new Profile();
        profile.id = member.playerId();
        profile.commissionBps = 2000;

        var result = views.list(batch, member, true, profile);

        assertEquals(ids, result.stream().map(view -> view.get("id")).toList());
        assertTrue(result.stream().allMatch(view -> view.get("earnings").equals(800)
            && !view.containsKey("contactWechat") && !view.containsKey("contactWechatEnc")));
        verify(orders).membersForOrders(ids);
        verify(orders).eventsForOrders(ids);
        verifyNoMoreInteractions(orders);
        verifyNoInteractions(catalog, ledger, crypto);
    }

    @Test void batchKeepsTeamTimelineVisibilityAndRequiresEveryShareForPaidStatus() {
        var mine = order("mine");
        var other = order("other");
        mine.settlementId = "settlement-mine";
        other.settlementId = "settlement-other";
        mine.playerId = member.playerId();
        other.playerId = "other-player";
        var ids = List.of(mine.id, other.id);
        var teamMember = member(mine.id, mine.playerId);
        var assistant = member(other.id,"assistant");
        var otherMember = member(other.id, other.playerId);
        var first = new Event();
        first.orderId = mine.id;
        first.id = "first";
        var second = new Event();
        second.orderId = mine.id;
        second.id = "second";
        when(orders.membersForOrders(ids)).thenReturn(List.of(teamMember, otherMember, assistant));
        when(orders.eventsForOrders(ids)).thenReturn(List.of(first, second));
        when(ledger.paidSharesForOrders(ids)).thenReturn(List.of(paidShare(teamMember), paidShare(otherMember)));
        when(crypto.decrypt("cipher-mine")).thenReturn("member_contact");

        var result = views.list(List.of(mine, other), member, false, null);

        assertEquals("member_contact", result.getFirst().get("contactWechat"));
        assertEquals(List.of(teamMember), result.getFirst().get("team"));
        assertEquals(List.of(first, second), result.getFirst().get("timeline"));
        assertEquals("paid", result.getFirst().get("settlementStatus"));
        assertFalse(result.getLast().containsKey("contactWechat"));
        assertEquals(List.of(otherMember, assistant), result.getLast().get("team"));
        assertEquals(List.of(), result.getLast().get("timeline"));
        assertEquals("credited", result.getLast().get("settlementStatus"));
        verify(orders).membersForOrders(ids);
        verify(orders).eventsForOrders(ids);
        verify(ledger).paidSharesForOrders(ids);
        verify(crypto).decrypt("cipher-mine");
        verifyNoMoreInteractions(orders, ledger, crypto);
        verifyNoInteractions(catalog);
    }

    private static Order order(String id) {
        var order = new Order();
        order.id = id;
        order.bossId = "buyer";
        order.contactWechatEnc = "cipher-" + id;
        order.memberCommission = true;
        order.amount = 1000;
        order.refundStatus = "none";
        return order;
    }

    private static Member member(String orderId, String playerId) {
        var member = new Member();
        member.orderId = orderId;
        member.playerId = playerId;
        return member;
    }

    private static Income paidShare(Member member) {
        var share = new Income();
        share.orderId = member.orderId;
        share.playerId = member.playerId;
        return share;
    }
}
