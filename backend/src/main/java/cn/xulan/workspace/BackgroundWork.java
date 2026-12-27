package cn.xulan.workspace;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.LoggerFactory;

/** Each queued event only accelerates work already recoverable from MySQL. */
@Configuration
public class BackgroundWork {
    @Bean ThreadPoolTaskExecutor noticeExecutor(){return executor("notice-",2,256);}
    @Bean ThreadPoolTaskExecutor dispatchExecutor(){return executor("dispatch-",2,32);}
    @Bean ThreadPoolTaskExecutor previewExecutor(){return executor("preview-",2,32);}

    private ThreadPoolTaskExecutor executor(String name,int threads,int capacity) {
        var executor=new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix(name);
        executor.setCorePoolSize(threads);
        executor.setMaxPoolSize(threads);
        executor.setQueueCapacity(capacity);
        // Never run in the committing request. Recovery will pick up the durable row.
        var rejected=new AtomicLong();
        executor.setRejectedExecutionHandler((task,pool)->{
            long count=rejected.incrementAndGet();
            if(count==1||count%100==0)
                LoggerFactory.getLogger(BackgroundWork.class).warn(
                    "Worker {} has deferred {} wakeups to durable recovery, queued={}, active={}",
                    name,count,pool.getQueue().size(),pool.getActiveCount());
        });
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(15);
        return executor;
    }
}
