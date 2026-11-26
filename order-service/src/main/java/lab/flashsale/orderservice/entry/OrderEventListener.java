package lab.flashsale.orderservice.entry;

import lab.flashsale.common.Topics;
import lab.flashsale.common.event.EventCodec;
import lab.flashsale.orderservice.service.EventRecorder;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Consumes the orders topic into Postgres (group order-writers). The container commits each record's offset only
 * after this method returns, that is after the event's transaction committed; errors go to PipelineConfig's handler.
 */
@Component
public class OrderEventListener {

  public static final String ID = "order-writers";

  private final EventRecorder recorder;

  public OrderEventListener(EventRecorder recorder) {
    this.recorder = recorder;
  }

  @KafkaListener(id = ID, groupId = ID, topics = Topics.ORDERS)
  public void onEvent(String value) {
    recorder.record(EventCodec.decode(value));
  }
}
