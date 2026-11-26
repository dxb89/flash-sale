package lab.flashsale.orderservice.port;

import java.util.List;
import lab.flashsale.orderservice.domain.Charge;
import lab.flashsale.orderservice.domain.PaymentResult;
import lab.flashsale.orderservice.domain.SucceededCharge;

/**
 * A payment provider, as a real one (Stripe and the like) behaves: idempotent by key, may answer pending and send the
 * result to the webhook later, refunds by the same key.
 */
public interface PaymentProvider {

  /** Charges once per idempotency key: a retry returns the first charge's current state, never a second charge. */
  PaymentResult charge(Charge charge);

  /** Refunds the charge with this key; true when this call refunded it, false when it already was. */
  boolean refund(String idempotencyKey);

  /** Every charge that succeeded and was not refunded, as a real provider's "list charges" gives them. */
  List<SucceededCharge> succeededCharges();
}
