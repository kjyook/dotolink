package com.pinpop.savedplacecard.bootstrap.recommendation;
import com.pinpop.savedplacecard.application.port.in.recommendation.BackfillRecommendationPlacesUseCase;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import tools.jackson.databind.json.JsonMapper;
public final class RecommendationBackfillMain {
    private RecommendationBackfillMain(){}
    public static void main(String[] args){
        var options=Options.parse(args);
        var app=new SpringApplication(com.pinpop.PinpopBackendApplication.class);app.setWebApplicationType(WebApplicationType.NONE);
        app.setDefaultProperties(java.util.Map.of("spring.main.banner-mode","off","logging.level.root","OFF"));
        try(var context=app.run("--spring.profiles.active=api")){
            var page=context.getBean(BackfillRecommendationPlacesUseCase.class).run(options.limit(),options.after());
            System.out.println(JsonMapper.builder().build().writeValueAsString(page));
        }
    }
    record Options(int limit,String after){
        static Options parse(String[] args){
            int limit=20;String after=null;boolean seenLimit=false;
            for(int i=0;i<args.length;i++){
                String flag=args[i];if(i+1>=args.length)throw invalid();String value=args[++i];
                if("--limit".equals(flag)&&!seenLimit){
                    seenLimit=true;try{limit=Integer.parseInt(value);}catch(NumberFormatException bad){throw invalid();}
                }else if("--after".equals(flag)&&after==null)after=value;else throw invalid();
            }
            if(limit<1||limit>20||after!=null&&!after.matches("[aps]:(?:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})?"))throw invalid();
            return new Options(limit,after);
        }
        private static IllegalArgumentException invalid(){return new IllegalArgumentException("Expected --limit 1..20 [--after <cursor>]");}
    }
}
