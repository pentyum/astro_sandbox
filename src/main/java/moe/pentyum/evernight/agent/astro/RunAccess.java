package moe.pentyum.evernight.agent.astro;

import org.springframework.web.server.ResponseStatusException;

final class RunAccess {
    private RunAccess(){}

    // While a PvP room is active, even a moderator can only replay their own runs.
    static boolean canReadLive(RunJournal journal,Accounts.User viewer,String run){
        return !journal.privateLiveRun(run) || journal.ownerOf(run)==viewer.id();
    }

    static boolean canOpenArchive(RunJournal journal,Accounts.User viewer,String id,String child,
                                  boolean read,boolean post){
        if(!read && !(post && "/video".equals(child)))return false;
        if(!"/code-audit".equals(child) && journal.matchParticipant(id,viewer.id()))return true;
        try{return journal.ownerOf(id)==viewer.id();}
        catch(ResponseStatusException missing){
            if(missing.getStatusCode().value()!=404)throw missing;
            return false;
        }
    }
}
