package codes.castled.allium.portable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeSettlementTest {
    @TempDir Path root;
    final UUID buyer = UUID.randomUUID(), seller = UUID.randomUUID(), id = UUID.randomUUID();

    @Test void simultaneousPaymentAndRepeatedLookupUseOneReceipt() throws Exception {
        var world = Files.createDirectories(root.resolve("world"));
        var folder = Files.createDirectories(root.resolve("plugins/Allium"));
        var nativeStore = new NativeEconomy(folder);
        assertTrue(nativeStore.setBalance(buyer,"Buyer",new BigDecimal("17.51")));
        assertTrue(nativeStore.setBalance(seller,"Seller",BigDecimal.ZERO));
        assertEquals("ABSENT",AlliumEconomyApi.settleNative(world,this,id,buyer,seller,875,true));
        var pool = Executors.newFixedThreadPool(6);
        try {
            List<Callable<String>> attempts = new ArrayList<>();
            for(int i=0; i<32; i++) attempts.add(() -> AlliumEconomyApi.settleNative(world,this,id,buyer,seller,875,false));
            for (var answer : pool.invokeAll(attempts)) assertEquals("PAID",answer.get());
        } finally { pool.shutdownNow(); }
        assertEquals(new BigDecimal("8.76"),AlliumEconomyApi.getBalance(world,buyer));
        assertEquals(new BigDecimal("8.75"),AlliumEconomyApi.getBalance(world,seller));
        assertEquals("PAID",new NativeEconomy(folder).settle(id,buyer,seller,875,true));
        assertThrows(IllegalStateException.class,()->nativeStore.settle(id,buyer,seller,876,false));
        assertThrows(IllegalStateException.class,()->nativeStore.settle(id,seller,buyer,875,true));
    }

    @Test void corruptedAccountIsNeverOverwritten() throws Exception {
        var file = root.resolve("economy.properties");
        var record = "bal."+seller+"=invalid\n"+"bal."+buyer+"=100.00\n";
        Files.writeString(file,record);
        assertThrows(java.io.IOException.class,()->new NativeEconomy(root).settle(id,buyer,seller,100,false));
        assertEquals(record,Files.readString(file));
    }

    @Test void declinedReceiptDoesNotChangeAfterFunding() throws Exception {
        NativeEconomy economy = new NativeEconomy(root);
        assertEquals("DECLINED",economy.settle(id,buyer,seller,100,false));
        assertTrue(economy.setBalance(buyer,"Buyer",BigDecimal.TEN));
        assertEquals("DECLINED",new NativeEconomy(root).settle(id,buyer,seller,100,false));
        assertEquals(new BigDecimal("10.00"),economy.balance(buyer));
        assertThrows(IllegalArgumentException.class,()->economy.settle(UUID.randomUUID(),buyer,buyer,5,false));
        assertThrows(IllegalArgumentException.class,()->economy.settle(UUID.randomUUID(),buyer,seller,-1,false));
    }
}
