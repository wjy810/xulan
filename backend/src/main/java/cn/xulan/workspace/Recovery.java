package cn.xulan.workspace;

import cn.xulan.core.Db;
import cn.xulan.core.WorkLeases;
import cn.xulan.delivery.Dispatch;
import cn.xulan.delivery.PreviewJobs;
import cn.xulan.ops.OperationsMetrics;
import cn.xulan.ops.OperationsMetrics.Task;
import cn.xulan.storage.Vault;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="app.scheduler",havingValue="true",matchIfMissing=true)
public class Recovery {
    private final Dispatch dispatch;
    private final Deadlines deadlines;
    private final NoticeOutbox notices;
    private final Vault vault;
    private final Db db;
    private final WorkLeases leases;
    private final PreviewJobs previews;
    private final OperationsMetrics metrics;
    public Recovery(Dispatch dispatch,Deadlines deadlines,NoticeOutbox notices,Vault vault,Db db,WorkLeases leases,PreviewJobs previews,
                    OperationsMetrics metrics){
        this.metrics=metrics;
        this.previews=previews;
        this.leases=leases;
        this.dispatch=dispatch;this.deadlines=deadlines;this.notices=notices;this.vault=vault;this.db=db;
    }
    @Scheduled(fixedDelayString="${app.dispatch-poll:3000}",initialDelay=2000)
    public void dispatch(){metrics.run(Task.DISPATCH,dispatch::recover);}
    @Scheduled(fixedDelayString="${app.preview-poll:3000}",initialDelay=2000)
    public void previews(){metrics.run(Task.PREVIEW,previews::recover);}
    @Scheduled(fixedDelayString="${app.notice-poll:5000}",initialDelay=2000)
    public void deliver(){metrics.run(Task.NOTICES,()->leases.maintenance("notices",notices::recover));}
    @Scheduled(fixedDelayString="${app.deadline-poll:60000}",initialDelay=5000)
    public void deadlines(){metrics.run(Task.DEADLINES,()->leases.maintenance("deadlines",deadlines::check));}
    @Scheduled(fixedDelay=3600000,initialDelay=30000)
    public void cleanup(){
        metrics.run(Task.CLEANUP,()->leases.maintenance("cleanup",this::clean));
    }
    private void clean(){
        vault.cleanup();
        db.update("DELETE FROM work_lease WHERE expires_at<UTC_TIMESTAMP(3)-INTERVAL 1 DAY LIMIT 10000");
        db.update("DELETE FROM session_token WHERE expires_at<=?",db.now());
        db.update("DELETE FROM auth_attempt WHERE resets_at<=? LIMIT 10000",db.now());
    }
}
