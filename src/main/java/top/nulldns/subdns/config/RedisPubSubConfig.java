package top.nulldns.subdns.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.data.redis.listener.adapter.MessageListenerAdapter;
import top.nulldns.subdns.config.finalconfig.PubSubChannel;
import top.nulldns.subdns.service.infra.EventSubscriberService;

@Configuration
public class RedisPubSubConfig {
    /**
     * REFRESH 채널 구독용 Redis Pub/Sub 리스너 컨테이너 등록
     */
    @Bean
    public RedisMessageListenerContainer redisMessageListenerContainer(
            RedisConnectionFactory redisConnectionFactory,
            MessageListenerAdapter listenerAdapter
    ) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(redisConnectionFactory);
        container.addMessageListener(listenerAdapter, new ChannelTopic(PubSubChannel.REFRESH.name()));
        return container;
    }

    /**
     * EventSubscriberService.onMessage 호출용 문자열 메시지 어댑터 등록
     */
    @Bean
    public MessageListenerAdapter listenerAdapter(EventSubscriberService subscriber) {
        MessageListenerAdapter adapter = new MessageListenerAdapter(subscriber, "onMessage");
        adapter.setSerializer(new org.springframework.data.redis.serializer.StringRedisSerializer());
        return adapter;
    }


}
