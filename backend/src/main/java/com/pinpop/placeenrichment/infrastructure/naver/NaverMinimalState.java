package com.pinpop.placeenrichment.infrastructure.naver;

import java.util.*;
import java.util.regex.Pattern;
import com.pinpop.placeenrichment.domain.mapfirst.NaverJointEvidence.ParserReason;

/** Finds data literals, never executes surrounding scripts or assumes their complete grammar. */
final class NaverMinimalState {
    private static final Pattern SCRIPTS=Pattern.compile("(?is)<script\\b[^>]*>(.*?)</script\\s*>");
    record Scan(List<NaverApolloState> states,ParserReason reason,boolean incomplete){
        Scan{states=List.copyOf(states);}
    }
    private record Literal(String marker,NaverApolloState state){}
    private static final class Unsupported extends RuntimeException{
        Unsupported(){super("unsupported static data boundary",null,false,false);}
    }
    private NaverMinimalState(){}
    static Scan read(String html,boolean mobile){
        if(html==null||html.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>NaverPublicHttpTransport.LIMIT)
            throw NaverApolloState.invalid();
        var accepted=new LinkedHashMap<String,NaverApolloState>();var ambiguous=new HashSet<String>();
        boolean incomplete=false;ParserReason reason=ParserReason.PRIMARY_NOT_FOUND;
        var scripts=SCRIPTS.matcher(html);
        while(scripts.find()){
            String script=scripts.group(1);var found=new ArrayList<Literal>();var touched=new HashSet<String>();
            try{
                scan(script,mobile,found,touched);
                for(var literal:found){
                    if(accepted.containsKey(literal.marker())||ambiguous.contains(literal.marker())){
                        accepted.remove(literal.marker());ambiguous.add(literal.marker());incomplete=true;reason=ParserReason.UNSUPPORTED_SCRIPT;
                    }else{int nodes=accepted.values().stream().mapToInt(NaverApolloState::nodeCount).sum()+literal.state().nodeCount();if(nodes>20000)throw NaverApolloState.invalid();accepted.put(literal.marker(),literal.state());}
                }
            }catch(Unsupported unsupported){
                // A later write must not leave an earlier state in this script authoritative.
                for(String marker:touched){accepted.remove(marker);ambiguous.add(marker);}
                if(!touched.isEmpty()||NaverApolloState.markers().stream().anyMatch(script::contains)){
                    incomplete=true;reason=ParserReason.UNSUPPORTED_SCRIPT;
                }
            }catch(IllegalArgumentException malformed){
                for(String marker:touched){accepted.remove(marker);ambiguous.add(marker);}
                incomplete=true;reason=ParserReason.INVALID_JSON;
            }
        }
        if(!accepted.isEmpty()&&!incomplete)reason=ParserReason.PROJECTED;
        return new Scan(List.copyOf(accepted.values()),reason,incomplete);
    }
    private static void scan(String script,boolean mobile,List<Literal> result,Set<String> touched){
        int position=gap(script,0);var assigned=new HashSet<String>();int statements=0;
        while(position<script.length()){
            if(++statements>20000)throw new Unsupported();
            if(script.charAt(position)==';'){position=gap(script,position+1);continue;}
            int start=position;boolean declaration=false;
            for(String keyword:List.of("var","let","const"))if(word(script,position,keyword)){
                declaration=true;position=gap(script,position+keyword.length());break;
            }
            String marker=null;
            for(String name:NaverApolloState.markers())if((!mobile||name.equals("window.__APOLLO_STATE__"))
                    &&script.startsWith(name,position)&&boundary(script,position+name.length())){marker=name;break;}
            if(marker==null){position=skipStatement(script,start);continue;}
            touched.add(marker);
            if(declaration&&marker.indexOf('.')>=0||!assigned.add(marker))throw new Unsupported();
            position=gap(script,position+marker.length());
            if(position>=script.length()||script.charAt(position)!='='||script.startsWith("==",position)||script.startsWith("=>",position))throw new Unsupported();
            int begin=gap(script,position+1);
            if(begin>=script.length()||script.charAt(begin)!='{')throw new Unsupported();
            int end=jsonEnd(script,begin);
            var literal=NaverApolloState.literal(script.substring(begin,end));result.add(new Literal(marker,literal));
            position=gap(script,end);
            if(position<script.length()&&script.charAt(position)!=';'
                    &&(!lineBreak(script,end,position)||continuesExpression(script,position)))throw new Unsupported();
        }
    }
    private static boolean continuesExpression(String text,int at){
        return ".[(+-*/%&|^<>=?:,`".indexOf(text.charAt(at))>=0
            ||word(text,at,"in")||word(text,at,"instanceof");
    }
    private static int skipStatement(String text,int start){
        var delimiters=new ArrayDeque<Character>();int i=start;boolean block=word(text,start,"function")||word(text,start,"class")
            ||word(text,start,"if")||word(text,start,"for")||word(text,start,"while")||word(text,start,"try")||word(text,start,"switch");
        while(i<text.length()){
            char c=text.charAt(i);
            if(c=='\''||c=='"'){i=stringEnd(text,i,c);continue;}
            if(c=='`')throw new Unsupported();
            if(c=='/'){
                if(i+1<text.length()&&(text.charAt(i+1)=='/'||text.charAt(i+1)=='*')){i=gap(text,i);continue;}
                throw new Unsupported();
            }
            if(c=='('||c=='['||c=='{'){if(delimiters.size()>=256)throw new Unsupported();delimiters.push(c);}
            else if(c==')'||c==']'||c=='}'){
                if(delimiters.isEmpty())throw new Unsupported();
                char open=delimiters.pop();if(c==')'&&open!='('||c==']'&&open!='['||c=='}'&&open!='{')throw new Unsupported();
                if(block&&c=='}'&&delimiters.isEmpty())return gap(text,i+1);
            }else if(c==';'&&delimiters.isEmpty())return gap(text,i+1);
            i++;
        }
        if(!delimiters.isEmpty())throw new Unsupported();return i;
    }
    private static int jsonEnd(String text,int start){
        var delimiters=new ArrayDeque<Character>();boolean string=false,escaped=false;
        for(int i=start;i<text.length();i++){
            char c=text.charAt(i);
            if(string){if(escaped)escaped=false;else if(c=='\\')escaped=true;else if(c=='"')string=false;continue;}
            if(c=='"'){string=true;continue;}
            if(c=='{'||c=='['){if(delimiters.size()>=32)throw NaverApolloState.invalid();delimiters.push(c);}
            else if(c=='}'||c==']'){
                if(delimiters.isEmpty())throw NaverApolloState.invalid();char open=delimiters.pop();
                if(c=='}'&&open!='{'||c==']'&&open!='[')throw NaverApolloState.invalid();
                if(delimiters.isEmpty())return i+1;
            }
        }
        throw NaverApolloState.invalid();
    }
    private static int gap(String text,int at){
        while(at<text.length()){
            char c=text.charAt(at);
            if(Character.isWhitespace(c)){at++;continue;}
            if(text.startsWith("//",at)){int end=text.indexOf('\n',at+2);if(end<0)return text.length();at=end+1;continue;}
            if(text.startsWith("/*",at)){int end=text.indexOf("*/",at+2);if(end<0)throw new Unsupported();at=end+2;continue;}
            break;
        }
        return at;
    }
    private static int stringEnd(String text,int at,char quote){
        for(int i=at+1;i<text.length();i++){
            char c=text.charAt(i);if(c=='\\'){if(++i>=text.length())throw new Unsupported();continue;}
            if(c==quote)return i+1;if(c=='\r'||c=='\n')throw new Unsupported();
        }
        throw new Unsupported();
    }
    private static boolean word(String text,int at,String word){return text.startsWith(word,at)&&boundary(text,at+word.length());}
    private static boolean boundary(String text,int at){return at==text.length()||!Character.isJavaIdentifierPart(text.charAt(at));}
    private static boolean lineBreak(String text,int start,int end){for(int i=start;i<end;i++)if(text.charAt(i)=='\n'||text.charAt(i)=='\r')return true;return false;}
}
