package pl.commercelink.orders.fulfilment;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** The supplier step for the items of one order the warehouse step left; only these items, never the order's other ones. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SupplierAllocationRequest {

    private String storeId;
    private String orderId;
    private List<String> itemIds;
}
