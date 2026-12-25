// SPDX-License-Identifier: GPL-2.0-or-later
// Separate command-line process: aoTuV Ogg input, validated Wwise output.
package main
import ("crypto/ed25519"; "encoding/hex"; "fmt"; "os"; wem "github.com/pas2k/wav2wem")
func main(){
 if len(os.Args)==4 && os.Args[1]=="verify-resources" {
  pub,_:=hex.DecodeString("a3e6f3c6ea0a9d05fa032ae0544e9e371782c818c9b071d925e4a8f6c8f0d7cc")
  sig,err:=hex.DecodeString(os.Args[3])
  if err!=nil || len(sig)!=ed25519.SignatureSize {os.Exit(2)}
  data,err:=os.ReadFile(os.Args[2])
  if err!=nil || !ed25519.Verify(pub,data,sig) {os.Exit(1)}
  return
 }
 if len(os.Args)!=3 {fmt.Fprintln(os.Stderr,"usage: android-wem input.ogg output.wem");os.Exit(2)}
 input,err:=os.ReadFile(os.Args[1]);if err!=nil{fmt.Fprintln(os.Stderr,err);os.Exit(1)}
 output,err:=wem.BuildWem(input,wem.Options{IncludeHash:true});if err==nil{err=os.WriteFile(os.Args[2],output,0600)}
 if err!=nil {fmt.Fprintln(os.Stderr,err);os.Exit(1)}
}
