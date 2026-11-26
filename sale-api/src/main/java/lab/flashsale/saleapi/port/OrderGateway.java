package lab.flashsale.saleapi.port;

/** order-service's payment endpoint. */
public interface OrderGateway {

  /** Forwards the user's access token; order-service verifies it again and pays that user's hold. Never throws. */
  PayReply pay(String accessToken);
}
