import org.json.*;
import java.nio.file.*;
import java.util.*;
import com.locusable.admh.prompts.AppPrompts;
import com.locusable.admh.application.memory.*;
import com.locusable.admh.application.time.DateTimeSkill;
import com.locusable.admh.domain.memory.DailySummaryValidation;
class ExportAdmh {
 public static void main(String[] args) throws Exception {
  var p=MemorySkillPrompts.INSTANCE;
  var extraction=new MemoryExtractionTool(Map.of(), Map.of(), (a,b,c,d)->null);
  var result=new JSONObject().put("extract_memories",p.memoryExtraction("__ZONE__")).put("partition_topics",p.topicPartition()).put("summarize_topic",p.topicSummary()).put("summarize_day",p.dailySummary()).put("resolve_datetime",DateTimeSkill.INSTANCE.getDefinition().getContent()).put("cardSchema",extraction.getOutputSchema()).put("daySchema",DailySummaryValidation.INSTANCE.getSchema());
  for(String lang:new String[]{"zh","en"}) for(boolean fixed:new boolean[]{true,false}) {
    var text=AppPrompts.Agents.INSTANCE.background(AppPrompts.Common.INSTANCE.language(lang),true,"__TOOL__",fixed,fixed?"":"search_sources, read_source","__RULES__");
    result.put(lang+(fixed?"Fixed":"Context"),text);
  }
  var registry=com.locusable.admh.application.conversation.ChatAgentProtocol.INSTANCE.getSkills();
  var skills=new JSONObject();
  for(String name:new String[]{"memory-assistant","resolve_datetime",com.locusable.admh.application.time.SearchDateRangeSkill.name}) skills.put(name,registry.load(name));
  var tools=new JSONArray(); for(var spec:com.locusable.admh.application.conversation.ChatAgentProtocol.INSTANCE.tools()) if(spec.getModelVisible()) tools.put(spec.responsesSchema()); result.put("chatTools", tools);
  result.put("chatSkills",skills);
  for(String lang:new String[]{"zh","en"}) result.put(lang+"Chat", AppPrompts.Agents.INSTANCE.chat(AppPrompts.Common.INSTANCE.language(lang),registry.catalog()));
  Files.writeString(Path.of(args[0]),result.toString(2));
 }
}
